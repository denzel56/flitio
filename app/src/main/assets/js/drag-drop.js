/* Drag & drop over the whole window (FR-3.1): a drop works on any screen
 * state, including the waiting screen, so queued files are never lost. */

import { addFiles } from './upload-queue.js';
import { collectDroppedFiles } from './folder-traversal.js';
import { errorMessage } from './errors.js';
import { showToast } from './toast.js';

const dropZone = document.querySelector('#drop-zone');
const dropOverlay = document.querySelector('#drop-overlay');

/* Enter/leave events fire per child element: the depth counter keeps the
   overlay visible while the pointer moves inside the page. */
let dragDepth = 0;

/** Bind window-level drag handlers; called once by app.js. */
export function initDragDrop() {
  window.addEventListener('dragenter', (dragEvent) => {
    if (!dragContainsFiles(dragEvent)) {
      return;
    }
    dragEvent.preventDefault();
    dragDepth += 1;
    showDropOverlay();
  });

  window.addEventListener('dragover', (dragEvent) => {
    if (!dragContainsFiles(dragEvent)) {
      return;
    }
    /* Without preventDefault the browser opens the dropped file instead. */
    dragEvent.preventDefault();
  });

  window.addEventListener('dragleave', (dragEvent) => {
    /* Leaving the window entirely: relatedTarget is null — reset the counter
       so the overlay cannot stick when no matching enter fires again. */
    if (dragEvent.relatedTarget === null) {
      dragDepth = 0;
    } else {
      dragDepth = Math.max(0, dragDepth - 1);
    }
    if (dragDepth === 0) {
      hideDropOverlay();
    }
  });

  window.addEventListener('drop', (dragEvent) => {
    dragEvent.preventDefault();
    dragDepth = 0;
    hideDropOverlay();
    /* Issue #44: folders arrive as entries, not files — collectDroppedFiles
       reads the transfer synchronously enough for browsers that invalidate
       DataTransferItem after the event returns. */
    collectDroppedFiles(dragEvent.dataTransfer).then((result) => {
      if (result.error) {
        showToast(errorMessage(result.error, null));
        return;
      }
      if (result.files.length > 0) {
        addFiles(result.files);
      }
    });
  });
}

function dragContainsFiles(dragEvent) {
  const transfer = dragEvent.dataTransfer;
  if (!transfer?.types) {
    return false;
  }
  return Array.from(transfer.types).includes('Files');
}

function showDropOverlay() {
  dropOverlay.hidden = false;
  dropZone.classList.add('is-over');
}

function hideDropOverlay() {
  dropOverlay.hidden = true;
  dropZone.classList.remove('is-over');
}
