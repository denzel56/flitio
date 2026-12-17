/* File list of the phone: GET /files, download links GET /files/{id} and
   "delete from list" DELETE /files/{id} (hide only — the bytes stay in
   Download/flitio, FR-3b.4; this page never promises disk removal). */

import { text } from './i18n.js';
import { formatDateTime, formatSize } from './format.js';
import { errorMessage, parseErrorPayload } from './errors.js';
import { showToast } from './toast.js';
import { connection, timeoutSignal } from './connection.js';

const FILE_ID_PATTERN = /^[a-f0-9]{6,32}$/;

const incomingGroup = document.querySelector('#incoming-group');
const incomingList = document.querySelector('#incoming-list');
const outgoingGroup = document.querySelector('#outgoing-group');
const outgoingList = document.querySelector('#outgoing-list');
const emptyState = document.querySelector('#empty-state');

const FILES_REQUEST_TIMEOUT_MILLIS = 10000;

let filesRequestInFlight = false;
/* Set when a refresh attempt failed: the next successful status poll retries
   even if the counters have not changed since. */
let filesRefreshNeeded = false;

/** True when the last refresh attempt failed and should be retried. */
export function isFilesRefreshNeeded() {
  return filesRefreshNeeded;
}

/** Refresh both groups from the server; guarded so polls and clicks never overlap. */
export function refreshFiles() {
  if (filesRequestInFlight || !connection.isOnline) {
    return;
  }
  filesRequestInFlight = true;
  fetch('/files', { cache: 'no-store', signal: timeoutSignal(FILES_REQUEST_TIMEOUT_MILLIS) })
    .then((response) => {
      if (!response.ok) {
        throw new Error('files request failed');
      }
      return response.json();
    })
    .then((fileList) => {
      filesRefreshNeeded = false;
      renderFiles(fileList);
    })
    .catch(() => {
      /* the next successful status poll retries */
      filesRefreshNeeded = true;
    })
    .finally(() => {
      filesRequestInFlight = false;
    });
}

function renderFiles(fileList) {
  const incomingFiles = Array.isArray(fileList.incoming) ? fileList.incoming : [];
  const outgoingFiles = Array.isArray(fileList.outgoing) ? fileList.outgoing : [];
  renderFileGroup(incomingList, incomingFiles);
  renderFileGroup(outgoingList, outgoingFiles);
  incomingGroup.hidden = incomingFiles.length === 0;
  outgoingGroup.hidden = outgoingFiles.length === 0;
  emptyState.hidden = incomingFiles.length > 0 || outgoingFiles.length > 0;
}

function renderFileGroup(listElement, files) {
  listElement.textContent = '';
  for (const fileEntry of files) {
    /* Never build a URL from an id the server should not have sent. */
    if (typeof fileEntry.id !== 'string' || !FILE_ID_PATTERN.test(fileEntry.id)) {
      continue;
    }
    listElement.append(buildFileRow(fileEntry));
  }
}

function buildFileRow(fileEntry) {
  const rowElement = document.createElement('li');
  rowElement.className = 'row';

  const topRow = document.createElement('div');
  topRow.className = 'row-top';
  const nameElement = document.createElement('span');
  nameElement.className = 'name';
  /* Issue #44: files from a folder show their path inside Download/flitio/ */
  const dir = typeof fileEntry.dir === 'string' ? fileEntry.dir : '';
  const baseName = typeof fileEntry.name === 'string' ? fileEntry.name : '';
  nameElement.textContent = dir ? `${dir}/${baseName}` : baseName;
  nameElement.title = nameElement.textContent;
  topRow.appendChild(nameElement);

  const metaParts = [];
  if (typeof fileEntry.size === 'number') {
    metaParts.push(formatSize(fileEntry.size));
  }
  if (typeof fileEntry.createdAt === 'number' && fileEntry.createdAt > 0) {
    metaParts.push(formatDateTime(fileEntry.createdAt));
  }

  const bottomRow = document.createElement('div');
  bottomRow.className = 'row-bottom';
  const metaElement = document.createElement('span');
  metaElement.className = 'meta';
  metaElement.textContent = metaParts.join(' · ');

  const actionsElement = document.createElement('span');
  actionsElement.className = 'actions';

  const downloadLink = document.createElement('a');
  downloadLink.className = 'btn btn-accent btn-sm';
  downloadLink.href = `/files/${fileEntry.id}`;
  downloadLink.textContent = text('download');

  const hideButton = document.createElement('button');
  hideButton.type = 'button';
  hideButton.className = 'btn btn-neutral btn-sm';
  hideButton.textContent = text('delete_from_list');
  hideButton.addEventListener('click', () => hideFile(fileEntry.id));

  actionsElement.append(downloadLink, hideButton);
  bottomRow.append(metaElement, actionsElement);
  rowElement.append(topRow, bottomRow);
  return rowElement;
}

function hideFile(fileId) {
  fetch(`/files/${fileId}`, { method: 'DELETE' })
    .then((response) => {
      if (response.status === 204) {
        refreshFiles();
        return null;
      }
      if (response.status === 404) {
        showToast(errorMessage('not_found', null));
        return null;
      }
      return response.text().then((responseText) => {
        const payload = parseErrorPayload(responseText);
        showToast(errorMessage(payload ? payload.error : 'unknown', payload));
      });
    })
    .catch(() => {
      showToast(errorMessage('network_error', null));
    });
}
