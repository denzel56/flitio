/* Per-file upload limit checks (issue #42): pure functions over the
 * `maxFileSize` bytes value that GET /status publishes. Kept out of
 * upload-queue.js so Node can import them without a DOM. */

/** Files at or above this share of the limit get a pre-upload warning. */
export const NEAR_LIMIT_RATIO = 0.9;

/** True when the size is over the limit (unknown limit → false; the server still enforces it). */
export function exceedsLimit(size, maxFileSize) {
  return typeof maxFileSize === 'number' && size > maxFileSize;
}

/** True when the size is within [NEAR_LIMIT_RATIO] of the limit but not over it. */
export function isNearLimit(size, maxFileSize) {
  return (
    typeof maxFileSize === 'number' &&
    size > maxFileSize * NEAR_LIMIT_RATIO &&
    size <= maxFileSize
  );
}
