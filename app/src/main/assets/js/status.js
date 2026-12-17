/* Status polling (FR-5.3): GET /status with backoff 1 → 2 → 4 → 8 → 15 → 30 s;
 * every 200 resets the backoff to 1 s and refreshes the file list. Owns the
 * connection UI: header pill, waiting screen «Ожидание телефона…», files area. */

import { text } from './i18n.js';
import { errorMessage, parseErrorPayload } from './errors.js';
import { connection, timeoutSignal } from './connection.js';
import { isFilesRefreshNeeded, refreshFiles } from './files.js';
import { pumpUploadQueue } from './upload-queue.js';

/* FR-5.3 backoff applies to failures; a healthy tab polls every 2 s — fast
   enough for FR-4.2 (a phone file appears in the browser within 2 s) and
   light enough for the phone (review of PR #24). */
const POLL_BACKOFF_MILLIS = [1000, 2000, 4000, 8000, 15000, 30000];
const POLL_SUCCESS_MILLIS = 2000;
const POLL_REQUEST_TIMEOUT_MILLIS = 10000;

const statusPill = document.querySelector('#status-pill');
const statusText = document.querySelector('#status-text');
const waitingSection = document.querySelector('#waiting-section');
const waitingError = document.querySelector('#waiting-error');
const filesSection = document.querySelector('#files-section');

let pollFailureCount = 0;
let pollTimer = null;
let lastKnownFileCounts = null;

/** First poll immediately; called once by app.js. */
export function startPolling() {
  updateConnectionUI();
  pollStatus();
}

function schedulePoll(delayMillis) {
  if (pollTimer) {
    clearTimeout(pollTimer);
  }
  pollTimer = setTimeout(pollStatus, delayMillis);
}

function pollStatus() {
  fetch('/status', { cache: 'no-store', signal: timeoutSignal(POLL_REQUEST_TIMEOUT_MILLIS) })
    .then((response) => {
      if (!response.ok) {
        return response.text().then((responseText) => {
          const payload = parseErrorPayload(responseText);
          handlePollFailure(payload ? payload.error : 'unknown');
        });
      }
      return response.json().then(handlePollSuccess);
    })
    .catch(() => {
      handlePollFailure('network_error');
    });
}

function handlePollSuccess(statusPayload) {
  const cameBackOnline = !connection.isOnline;
  connection.isOnline = true;
  if (typeof statusPayload?.maxFileSize === 'number') {
    connection.maxFileSize = statusPayload.maxFileSize;
  }
  pollFailureCount = 0;
  waitingError.hidden = true;
  waitingError.textContent = '';
  updateConnectionUI();

  const fileCounts = statusPayload?.files;
  const countsKey = fileCounts ? `${fileCounts.incoming}:${fileCounts.outgoing}` : null;
  const countsChanged = countsKey !== lastKnownFileCounts;
  lastKnownFileCounts = countsKey;
  /* GET /files is fetched only when something can have changed — reconnect,
     new/hidden file (counters from /status) or a previously failed refresh —
     and not on every poll (review of PR #24). */
  if (cameBackOnline || countsChanged || isFilesRefreshNeeded()) {
    refreshFiles();
  }
  if (cameBackOnline) {
    /* queued files start uploading again — the queue was never dropped */
    pumpUploadQueue();
  }
  schedulePoll(POLL_SUCCESS_MILLIS);
}

function handlePollFailure(errorCode) {
  connection.isOnline = false;
  pollFailureCount += 1;
  updateConnectionUI();
  /* A server-side rejection (403 and friends) gets its own text; a plain
     connection loss is already explained by the waiting title itself. */
  if (errorCode === 'network_error' || errorCode === 'unknown') {
    waitingError.hidden = true;
    waitingError.textContent = '';
  } else {
    waitingError.textContent = errorMessage(errorCode, null);
    waitingError.hidden = false;
  }
  const backoffIndex = Math.min(pollFailureCount - 1, POLL_BACKOFF_MILLIS.length - 1);
  schedulePoll(POLL_BACKOFF_MILLIS[backoffIndex]);
}

function updateConnectionUI() {
  statusPill.classList.toggle('is-online', connection.isOnline);
  statusText.textContent = text(connection.isOnline ? 'status_running' : 'status_waiting');
  waitingSection.hidden = connection.isOnline;
  filesSection.hidden = !connection.isOnline;
}
