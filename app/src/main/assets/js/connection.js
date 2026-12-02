/* Shared connection state of the page: status polling is the only writer,
   the upload queue and the file list are readers (their guards check it). */
export const connection = { isOnline: false };

/* AbortSignal.timeout is not available in every target browser yet: without
   it a request simply has no client-side deadline (same as before). */
export function timeoutSignal(timeoutMillis) {
  if (typeof AbortSignal !== 'undefined' && typeof AbortSignal.timeout === 'function') {
    return AbortSignal.timeout(timeoutMillis);
  }
  return undefined;
}
