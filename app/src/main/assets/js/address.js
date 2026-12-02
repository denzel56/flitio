/* Copy of the page address — one of the two blue buttons of spec #1
   (blue is reserved for download and address copy). */

import { text } from './i18n.js';
import { showToast } from './toast.js';

const copyButton = document.querySelector('#copy-button');

/** Bind the copy button; called once by app.js. */
export function initAddressCopy() {
  copyButton.addEventListener('click', copyAddress);
}

function copyAddress() {
  /* Copy the server address (scheme + host + port), never a deep link —
     a friend must get a working URL, not this tab's path (review of PR #24). */
  const pageUrl = window.location.origin || window.location.href;
  const confirmCopied = () => {
    copyButton.textContent = text('address_copied');
    setTimeout(() => {
      copyButton.textContent = text('copy_address');
    }, 1500);
  };
  if (navigator.clipboard?.writeText) {
    navigator.clipboard
      .writeText(pageUrl)
      .then(confirmCopied)
      .catch(() => fallbackCopy(pageUrl, confirmCopied));
  } else {
    fallbackCopy(pageUrl, confirmCopied);
  }
}

/* http:// on a LAN address is not a secure context, so the async Clipboard
   API is often unavailable — execCommand is the universal fallback. */
function fallbackCopy(value, onCopied) {
  const temporaryInput = document.createElement('textarea');
  temporaryInput.value = value;
  temporaryInput.setAttribute('readonly', '');
  temporaryInput.style.position = 'fixed';
  temporaryInput.style.opacity = '0';
  document.body.append(temporaryInput);
  temporaryInput.select();
  let copied = false;
  try {
    copied = document.execCommand('copy');
  } catch {
    copied = false;
  }
  temporaryInput.remove();
  if (copied) {
    onCopied();
  } else {
    showToast(text('copy_failed'));
  }
}
