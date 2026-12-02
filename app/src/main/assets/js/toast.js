/* Toast for global errors: red text + a close action (spec #1: red is used
   only for errors that offer a way out). */

const toast = document.querySelector('#toast');
const toastText = document.querySelector('#toast-text');
const toastClose = document.querySelector('#toast-close');

const TOAST_AUTO_HIDE_MILLIS = 12000;

let toastTimer = null;

export function showToast(message) {
  toastText.textContent = message;
  toast.hidden = false;
  if (toastTimer) {
    clearTimeout(toastTimer);
  }
  toastTimer = setTimeout(hideToast, TOAST_AUTO_HIDE_MILLIS);
}

export function hideToast() {
  toast.hidden = true;
  if (toastTimer) {
    clearTimeout(toastTimer);
    toastTimer = null;
  }
}

/** Bind the close button; called once by app.js. */
export function initToast() {
  toastClose.addEventListener('click', hideToast);
}
