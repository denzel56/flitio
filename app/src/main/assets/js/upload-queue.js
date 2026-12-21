/* Upload queue: every picked/dropped file is its own POST /upload (FR-3.1),
 * processed one at a time. Per-file progress via XHR upload.onprogress with
 * percent, speed and ETA (FR-3.2); states waiting → uploading → done | error.
 *
 * A folder drop (issue #44) arrives as {file, relativePath, rootName} items:
 * each file is sent with an optional `dir` multipart field (its path inside
 * Download/flitio/, the dropped root folder included), and all files of one
 * dropped folder share a summary row with the aggregate progress above their
 * individual rows.
 *
 * The queue survives connection loss (FR-5.4): waiting items stay in place
 * while the phone is unreachable and resume after the next successful poll. */

import { text } from './i18n.js';
import { formatEta, formatSize, formatSpeed, progressPercent } from './format.js';
import { errorMessage, parseErrorPayload } from './errors.js';
import { exceedsLimit, isNearLimit } from './limits.js';
import { refreshFiles } from './files.js';
import { connection } from './connection.js';

/** Progress text/speed are sampled at most twice a second (spec #1: no animation longer than 200 ms). */
const PROGRESS_SAMPLE_MILLIS = 200;

const queueSection = document.querySelector('#queue-section');
const queueList = document.querySelector('#queue-list');

const uploadQueue = [];
/* Summary rows of dropped folders: rootName → {fill, meta, chip, members}. */
const groupElements = new Map();
let isUploading = false;

/** Append files to the queue and start pumping when the phone is online.
 *  Accepts plain File objects (picker) and {file, relativePath, rootName}
 *  items from a folder drop (issue #44). */
export function addFiles(items) {
  for (const item of items) {
    const fromFolder = item !== null && typeof item === 'object' && 'file' in item;
    const fileObject = fromFolder ? item.file : item;
    const relativePath = fromFolder && typeof item.relativePath === 'string' ? item.relativePath : '';
    const rootName = fromFolder && typeof item.rootName === 'string' ? item.rootName : '';
    /* The queue row shows the path relative to the group header: under
       «сериал» the row reads «серия1.avi», while the title attribute keeps
       the full path inside Download/flitio/ (root folder included, owner
       decision 2026-12-17). The request still sends the bare file name. */
    const displayPath = pathBelowRoot(relativePath, rootName);
    const displayName = displayPath ? `${displayPath}/${fileObject.name}` : fileObject.name;
    const fullDisplayName = relativePath ? `${relativePath}/${fileObject.name}` : fileObject.name;
    /* Issue #42: the size is known upfront — an over-limit file becomes an
       instant error row, no request is ever sent for it. */
    const tooLarge = exceedsLimit(fileObject.size, connection.maxFileSize);
    uploadQueue.push({
      fileObject,
      fileName: displayName,
      fileTitle: fullDisplayName,
      relativePath,
      rootName,
      fileBytes: fileObject.size,
      totalBytes: fileObject.size,
      loadedBytes: 0,
      speedBytesPerSecond: 0,
      sampleTime: 0,
      sampleBytes: 0,
      state: tooLarge ? 'error' : 'waiting',
      errorCode: tooLarge ? 'file_too_large' : null,
      errorPayload: tooLarge ? { error: 'file_too_large', limit_bytes: connection.maxFileSize } : null,
      request: null,
      cancelled: false,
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

/** The part of `relativePath` below the dropped root folder ('' when equal). */
function pathBelowRoot(relativePath, rootName) {
  if (!rootName) {
    return relativePath;
  }
  if (relativePath === rootName) {
    return '';
  }
  if (relativePath.startsWith(`${rootName}/`)) {
    return relativePath.slice(rootName.length + 1);
  }
  return relativePath;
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
  if (exceedsLimit(item.fileObject.size, connection.maxFileSize)) {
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
  request.onabort = () => handleUploadAbort(item);

  const formData = new FormData();
  /* Issue #44: `dir` must precede `file` — the server reads multipart parts
     sequentially and stops at the file part, so a trailing `dir` would be
     drained after the save and silently ignored. */
  if (item.relativePath) {
    formData.append('dir', item.relativePath);
  }
  /* Issue #67: the exact file size — the server treats a stream that ends
     short of it as an aborted upload and cleans up the partial file. */
  formData.append('size', String(item.fileObject.size));
  formData.append('file', item.fileObject, item.fileObject.name);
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

/** Cancel the in-flight upload (issue #67): the abort closes the connection
 *  mid-body, the server sees a short read against the declared size and
 *  cleans up the partial file; the row is dropped by handleUploadAbort. */
function cancelUpload(item) {
  if (item.state !== 'uploading' || !item.request) {
    return;
  }
  item.cancelled = true;
  item.request.abort();
}

function handleUploadAbort(item) {
  if (item.cancelled) {
    releaseUploadSlot(item);
    const itemIndex = uploadQueue.indexOf(item);
    if (itemIndex >= 0) {
      uploadQueue.splice(itemIndex, 1);
    }
    renderQueue();
    pumpUploadQueue();
    return;
  }
  /* An abort we did not request keeps the old path (issue #67). */
  failUpload(item, 'network_error', null);
}

function renderQueue() {
  queueSection.hidden = uploadQueue.length === 0;
  queueList.textContent = '';
  groupElements.clear();

  /* Files of one dropped folder render as one block: summary row first,
     then its member rows (issue #44); root files keep their queue order. */
  const groups = new Map();
  for (const item of uploadQueue) {
    if (item.rootName) {
      if (!groups.has(item.rootName)) {
        groups.set(item.rootName, []);
      }
      groups.get(item.rootName).push(item);
    }
  }

  const emittedGroups = new Set();
  for (const item of uploadQueue) {
    if (item.rootName) {
      if (emittedGroups.has(item.rootName)) {
        continue;
      }
      emittedGroups.add(item.rootName);
      const members = groups.get(item.rootName);
      queueList.append(buildGroupRow(item.rootName, members));
      for (const member of members) {
        queueList.append(buildQueueRow(member));
      }
    } else {
      queueList.append(buildQueueRow(item));
    }
  }
}

/** Summary row of one dropped folder: name, aggregate bar, done/total (issue #44). */
function buildGroupRow(rootName, members) {
  const rowElement = document.createElement('li');
  rowElement.className = 'row row-group';

  const topRow = document.createElement('div');
  topRow.className = 'row-top';
  const nameElement = document.createElement('span');
  nameElement.className = 'name';
  nameElement.textContent = rootName;
  nameElement.title = rootName;
  const chipElement = document.createElement('span');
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
  bottomRow.append(metaElement);

  rowElement.append(topRow, barElement, bottomRow);
  groupElements.set(rootName, { fillElement, metaElement, chipElement, members });
  updateGroupDisplay(rootName);
  return rowElement;
}

/** Recompute one folder summary from its member rows. */
function updateGroupDisplay(rootName) {
  const group = groupElements.get(rootName);
  if (!group) {
    return;
  }
  let loaded = 0;
  let total = 0;
  let done = 0;
  let hasError = false;
  let hasUploading = false;
  for (const member of group.members) {
    total += member.totalBytes;
    loaded += member.state === 'done' ? member.totalBytes : member.loadedBytes;
    if (member.state === 'done') {
      done += 1;
    }
    if (member.state === 'error') {
      hasError = true;
    }
    if (member.state === 'uploading') {
      hasUploading = true;
    }
  }
  const percent = progressPercent(loaded, total);
  group.fillElement.style.width = `${percent}%`;
  group.metaElement.textContent = `${done}/${group.members.length} · ${percent}%`;
  const groupState = hasUploading
    ? 'uploading'
    : hasError
      ? 'error'
      : done === group.members.length
        ? 'done'
        : 'waiting';
  group.chipElement.className = `chip is-${groupState}`;
  group.chipElement.textContent = stateLabel(groupState);
}

function buildQueueRow(item) {
  const rowElement = document.createElement('li');
  rowElement.className = 'row';

  const topRow = document.createElement('div');
  topRow.className = 'row-top';
  const nameElement = document.createElement('span');
  nameElement.className = 'name';
  nameElement.textContent = item.fileName;
  nameElement.title = item.fileTitle;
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
    if (item.state === 'waiting' && isNearLimit(item.fileBytes, connection.maxFileSize)) {
      metaElement.textContent += ` · ${text('near_limit_warning')}`;
    }
    fillElement.style.width = item.state === 'done' ? '100%' : '0%';
  }
  if (item.state === 'uploading') {
    actionsElement.append(buildCancelButton(item));
  } else {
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
  /* The folder summary aggregates live progress too (issue #44). */
  updateGroupDisplay(item.rootName);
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

function buildIconButton(labelKey, onClick) {
  const button = buildActionButton('✕', onClick);
  button.className = 'btn btn-neutral btn-sm btn-icon';
  button.setAttribute('aria-label', text(labelKey));
  button.title = text(labelKey);
  return button;
}

function buildRemoveButton(item) {
  return buildIconButton('remove_item', () => removeQueueItem(item));
}

function buildCancelButton(item) {
  return buildIconButton('cancel_upload', () => cancelUpload(item));
}
