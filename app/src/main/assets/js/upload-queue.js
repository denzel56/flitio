/* Upload queue: every picked/dropped file is its own POST /upload (FR-3.1),
 * processed one at a time. Per-file progress via XHR upload.onprogress with
 * percent, speed and ETA (FR-3.2); states waiting → uploading → done | error.
 *
 * The queue survives connection loss (FR-5.4): waiting items stay in place
 * while the phone is unreachable and resume after the next successful poll. */

import { text } from './i18n.js';
import { formatEta, formatSize, formatSpeed, progressPercent } from './format.js';
import { errorMessage, parseErrorPayload } from './errors.js';
import { refreshFiles } from './files.js';
import { connection } from './connection.js';

/** Progress text/speed are sampled at most twice a second (spec #1: no animation longer than 200 ms). */
const PROGRESS_SAMPLE_MILLIS = 200;

/** Files at or above this share of the limit get a pre-upload warning (issue #42). */
const NEAR_LIMIT_RATIO = 0.9;

const queueSection = document.querySelector('#queue-section');
const queueList = document.querySelector('#queue-list');

const uploadQueue = [];
let isUploading = false;

/** Append files to the queue and start pumping when the phone is online. */
export function addFiles(fileList) {
  for (const file of fileList) {
    /* Issue #42: the size is known upfront — an over-limit file becomes an
       instant error row, no request is ever sent for it. */
    const tooLarge = exceedsLimit(file.size);
    uploadQueue.push({
      fileObject: file,
      fileName: file.name,
      fileBytes: file.size,
      totalBytes: file.size,
      loadedBytes: 0,
      speedBytesPerSecond: 0,
      sampleTime: 0,
      sampleBytes: 0,
      state: tooLarge ? 'error' : 'waiting',
      errorCode: tooLarge ? 'file_too_large' : null,
      errorPayload: tooLarge ? { error: 'file_too_large', limit_bytes: connection.maxFileSize } : null,
      request: null,
      fillElement: null,
      metaElement: null,
    });
  }
  renderQueue();
  pumpUploadQueue();
}

/** Initial render; called once by app.js. */
export function initQueue() {
  renderQueue();
}

/** Start the next waiting file if nothing is in flight and the phone answers. */
export function pumpUploadQueue() {
  if (!connection.isOnline || isUploading) {
    return;
  }
  const nextItem = uploadQueue.find((item) => item.state === 'waiting');
  if (!nextItem) {
    return;
  }
  isUploading = true;
  nextItem.state = 'uploading';
  renderQueue();
  startUpload(nextItem);
}

function startUpload(item) {
  /* Issue #42: re-check before the request exists — the limit may have
     arrived from /status after the file was queued. */
  if (exceedsLimit(item.fileObject.size)) {
    item.state = 'error';
    item.errorCode = 'file_too_large';
    item.errorPayload = { error: 'file_too_large', limit_bytes: connection.maxFileSize };
    isUploading = false;
    renderQueue();
    pumpUploadQueue();
    return;
  }

  item.loadedBytes = 0;
  item.speedBytesPerSecond = 0;
  item.sampleTime = 0;
  item.sampleBytes = 0;

  const request = new XMLHttpRequest();
  item.request = request;
  request.open('POST', '/upload');

  request.upload.onprogress = (progressEvent) => handleUploadProgress(item, progressEvent);
  request.onload = () => handleUploadLoad(item);
  request.onerror = () => failUpload(item, 'network_error', null);
  request.ontimeout = () => failUpload(item, 'network_error', null);
  request.onabort = () => failUpload(item, 'network_error', null);

  const formData = new FormData();
  formData.append('file', item.fileObject, item.fileName);
  request.send(formData);
}

function handleUploadProgress(item, progressEvent) {
  /* A stray event after the row turned done/error must not move its bar. */
  if (item.state !== 'uploading' || !progressEvent.lengthComputable) {
    return;
  }
  item.loadedBytes = progressEvent.loaded;
  if (progressEvent.total > 0) {
    item.totalBytes = progressEvent.total;
  }

  const now = Date.now();
  if (item.sampleTime === 0) {
    item.sampleTime = now;
    item.sampleBytes = progressEvent.loaded;
  } else {
    const elapsedSeconds = (now - item.sampleTime) / 1000;
    if (elapsedSeconds >= PROGRESS_SAMPLE_MILLIS / 1000) {
      const instantSpeed = (progressEvent.loaded - item.sampleBytes) / elapsedSeconds;
      if (instantSpeed > 0) {
        item.speedBytesPerSecond = item.speedBytesPerSecond > 0
          ? item.speedBytesPerSecond * 0.7 + instantSpeed * 0.3
          : instantSpeed;
      }
      item.sampleTime = now;
      item.sampleBytes = progressEvent.loaded;
    }
  }
  updateProgressDisplay(item);
}

function handleUploadLoad(item) {
  /* XHR can report a terminal state more than once (load after error):
     the slot is released only by the first report. */
  if (!item.request) {
    return;
  }
  const request = item.request;
  const status = request.status;
  if (status >= 200 && status < 300) {
    item.state = 'done';
    releaseUploadSlot(item);
    renderQueue();
    refreshFiles();
    pumpUploadQueue();
    return;
  }
  if (status === 0) {
    failUpload(item, 'network_error', null);
    return;
  }
  const payload = parseErrorPayload(request.responseText);
  failUpload(item, payload ? payload.error : 'unknown', payload);
}

function failUpload(item, errorCode, payload) {
  if (!item.request) {
    return;
  }
  item.state = 'error';
  item.errorCode = errorCode;
  item.errorPayload = payload;
  releaseUploadSlot(item);
  renderQueue();
  pumpUploadQueue();
}

function releaseUploadSlot(item) {
  item.request = null;
  isUploading = false;
}

function retryUpload(item) {
  if (item.state !== 'error') {
    return;
  }
  item.state = 'waiting';
  item.loadedBytes = 0;
  item.errorCode = null;
  item.errorPayload = null;
  renderQueue();
  pumpUploadQueue();
}

/** True when the size is over the server limit (unknown limit → false; the server still enforces it). */
function exceedsLimit(size) {
  return typeof connection.maxFileSize === 'number' && size > connection.maxFileSize;
}

/** True when the size is within [NEAR_LIMIT_RATIO] of the limit (issue #42 warning). */
function isNearLimit(size) {
  return (
    typeof connection.maxFileSize === 'number' &&
    size > connection.maxFileSize * NEAR_LIMIT_RATIO &&
    size <= connection.maxFileSize
  );
}

function removeQueueItem(item) {
  if (item.state === 'uploading') {
    return;
  }
  const itemIndex = uploadQueue.indexOf(item);
  if (itemIndex >= 0) {
    uploadQueue.splice(itemIndex, 1);
  }
  renderQueue();
}

function renderQueue() {
  queueSection.hidden = uploadQueue.length === 0;
  queueList.textContent = '';
  for (const item of uploadQueue) {
    queueList.append(buildQueueRow(item));
  }
}

function buildQueueRow(item) {
  const rowElement = document.createElement('li');
  rowElement.className = 'row';

  const topRow = document.createElement('div');
  topRow.className = 'row-top';
  const nameElement = document.createElement('span');
  nameElement.className = 'name';
  nameElement.textContent = item.fileName;
  nameElement.title = item.fileName;
  const chipElement = document.createElement('span');
  chipElement.className = `chip is-${item.state}`;
  chipElement.textContent = stateLabel(item.state);
  topRow.append(nameElement, chipElement);

  const barElement = document.createElement('div');
  barElement.className = 'bar';
  const fillElement = document.createElement('div');
  fillElement.className = 'fill';
  barElement.append(fillElement);

  const bottomRow = document.createElement('div');
  bottomRow.className = 'row-bottom';
  const metaElement = document.createElement('span');
  metaElement.className = 'meta';
  const actionsElement = document.createElement('span');
  actionsElement.className = 'actions';

  if (item.state === 'error') {
    metaElement.className = 'meta meta-error';
    metaElement.textContent = errorMessage(item.errorCode, item.errorPayload);
    actionsElement.append(buildActionButton(text('retry'), () => retryUpload(item)));
  } else if (item.state === 'uploading') {
    /* filled by updateProgressDisplay below */
  } else {
    metaElement.textContent = formatSize(item.fileBytes);
    if (item.state === 'waiting' && isNearLimit(item.fileBytes)) {
      metaElement.textContent += ` · ${text('near_limit_warning')}`;
    }
    fillElement.style.width = item.state === 'done' ? '100%' : '0%';
  }
  if (item.state !== 'uploading') {
    actionsElement.append(buildRemoveButton(item));
  }
  bottomRow.append(metaElement, actionsElement);

  rowElement.append(topRow, barElement, bottomRow);

  item.fillElement = fillElement;
  item.metaElement = metaElement;
  if (item.state === 'uploading') {
    updateProgressDisplay(item);
  }
  return rowElement;
}

function updateProgressDisplay(item) {
  if (!item.fillElement || !item.metaElement) {
    return;
  }
  const percent = progressPercent(item.loadedBytes, item.totalBytes);
  item.fillElement.style.width = `${percent}%`;
  const metaParts = [`${percent}%`];
  if (item.speedBytesPerSecond > 0) {
    metaParts.push(formatSpeed(item.speedBytesPerSecond));
    metaParts.push(formatEta(item.totalBytes, item.loadedBytes, item.speedBytesPerSecond));
  }
  item.metaElement.textContent = metaParts.join(' · ');
}

function stateLabel(uploadState) {
  const keyByState = {
    waiting: 'state_waiting',
    uploading: 'state_uploading',
    done: 'state_done',
    error: 'state_error',
  };
  return text(keyByState[uploadState] || 'state_waiting');
}

function buildActionButton(label, onClick) {
  const button = document.createElement('button');
  button.type = 'button';
  button.className = 'btn btn-neutral btn-sm';
  button.textContent = label;
  button.addEventListener('click', onClick);
  return button;
}

function buildRemoveButton(item) {
  const button = buildActionButton('✕', () => removeQueueItem(item));
  button.className = 'btn btn-neutral btn-sm btn-icon';
  button.setAttribute('aria-label', text('remove_item'));
  button.title = text('remove_item');
  return button;
}
