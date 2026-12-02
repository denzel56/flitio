/* Entry point: wires the modules together and starts the page. */

import { applyStaticLanguage } from './i18n.js';
import { addFiles, initQueue } from './upload-queue.js';
import { initToast } from './toast.js';
import { startPolling } from './status.js';
import { initDragDrop } from './drag-drop.js';
import { initAddressCopy } from './address.js';

const addressValue = document.querySelector('#address-value');
const pickButton = document.querySelector('#pick-button');
const fileInput = document.querySelector('#file-input');

function initialize() {
  applyStaticLanguage();
  addressValue.textContent = window.location.host;

  pickButton.addEventListener('click', () => fileInput.click());
  fileInput.addEventListener('change', () => {
    if (fileInput.files?.length) {
      addFiles(fileInput.files);
    }
    /* Reset so picking the same file again fires `change`. */
    fileInput.value = '';
  });

  initToast();
  initAddressCopy();
  initDragDrop();
  initQueue();
  /* Offline until the first poll answers — the waiting screen is the
     initial state, the queue below it accepts files right away. */
  startPolling();
}

initialize();
