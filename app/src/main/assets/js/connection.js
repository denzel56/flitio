/* Shared connection state of the page: status polling is the only writer,
   the upload queue and the file list are readers (their guards check it). */
export const connection = { isOnline: false };
