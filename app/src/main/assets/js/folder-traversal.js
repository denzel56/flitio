/* Dropped folders → a flat list of {file, relativePath, rootName} (issue #44).
 *
 * The browser hands a dropped directory over as FileSystemEntry objects
 * (`webkitGetAsEntry()`), not as files: folders are walked recursively through
 * FileSystemDirectoryReader.readEntries(), which yields at most ~100 entries
 * per call and must be repeated until it answers with an empty batch.
 *
 * Pure module (no DOM access at import): node --test drives it with mocks.
 *
 * Owner decisions (issue #44):
 *  - the dropped root folder IS part of the upload path — dragging
 *    `сериал/серия1.avi` uploads as dir `сериал` (owner decision 2026-12-17,
 *    reversing the earlier "root is transparent" choice: a flat folder lost
 *    its name otherwise); `rootName` powers the queue summary row;
 *  - at most [MAX_FILES_PER_DROP] files per drop, deeper nesting is the
 *    server's validation (FileNames.sanitizeDirPath).
 */

/** One drop collects at most this many files; more → `too_many_files`. */
export const MAX_FILES_PER_DROP = 500;

/**
 * Read a DataTransfer of a finished `drop` event. The DataTransferItem /
 * FileSystemEntry calls must happen synchronously — browsers invalidate them
 * once the event returns — so they run before the first `await` inside the
 * async walkers.
 *
 * Returns `{files, error}`; `error` is a machine code for the i18n dictionary
 * (`folders_unsupported`, `empty_folder`, `too_many_files`), never a sentence.
 */
export function collectDroppedFiles(transfer) {
  const items = transfer?.items ? Array.from(transfer.items).filter((item) => item.kind === 'file') : [];
  const canReadEntries = items.length > 0 && items.every((item) => typeof item.webkitGetAsEntry === 'function');

  if (canReadEntries) {
    const entries = items.map((item) => item.webkitGetAsEntry()).filter(Boolean);
    if (entries.length > 0) {
      return walkRoots(entries);
    }
  }

  /* Fallback: no entry API (old browsers). A dropped folder shows up either
     as an empty FileList or as a pseudo-file without a size — never upload
     those as if they were files (issue #44: that is what produced the bogus
     "no connection" error). */
  const plainFiles = Array.from(transfer?.files ?? []).filter((file) => typeof file.size === 'number');
  if (plainFiles.length > 0) {
    const files = plainFiles.map((file) => ({ file, relativePath: '', rootName: '' }));
    return Promise.resolve({ files, error: null });
  }
  if (transfer?.types && Array.from(transfer.types).includes('Files')) {
    return Promise.resolve({ files: [], error: 'folders_unsupported' });
  }
  return Promise.resolve({ files: [], error: null });
}

/** Walk every top-level entry of one drop. */
async function walkRoots(entries) {
  const files = [];
  const state = { overflow: false };
  let sawDirectory = false;

  for (const entry of entries) {
    if (state.overflow) break;
    if (entry.isFile) {
      files.push({ file: await fileOf(entry), relativePath: '', rootName: '' });
    } else if (entry.isDirectory) {
      sawDirectory = true;
      /* The dropped folder itself is part of the path (owner decision
         2026-12-17): children start at `<rootName>/`, not at the flitio
         root — a flat folder keeps its name on disk. */
      await walkDirectory(entry, entry.name, entry.name, files, state);
    }
  }

  if (state.overflow) {
    return { files: [], error: 'too_many_files' };
  }
  if (files.length === 0 && sawDirectory) {
    return { files: [], error: 'empty_folder' };
  }
  return { files, error: null };
}

/**
 * Collect every file below one directory; `dirPath` is where its files land
 * relative to `Download/flitio/` ('' = root), `rootName` the dropped folder
 * (the first path segment, used by the queue summary row).
 */
async function walkDirectory(directoryEntry, dirPath, rootName, files, state) {
  const children = await readAllEntries(directoryEntry.createReader());
  for (const child of children) {
    if (state.overflow) return;
    if (child.isFile) {
      files.push({ file: await fileOf(child), relativePath: dirPath, rootName });
      if (files.length > MAX_FILES_PER_DROP) {
        state.overflow = true;
        return;
      }
    } else if (child.isDirectory) {
      const childPath = dirPath ? `${dirPath}/${child.name}` : child.name;
      await walkDirectory(child, childPath, rootName, files, state);
    }
  }
}

/** readEntries() answers in batches (~100) — loop until it returns none. */
function readAllEntries(reader) {
  return new Promise((resolve, reject) => {
    const all = [];
    const readNextBatch = () => {
      reader.readEntries(
        (batch) => {
          if (batch.length === 0) {
            resolve(all);
            return;
          }
          all.push(...batch);
          readNextBatch();
        },
        reject,
      );
    };
    readNextBatch();
  });
}

/** FileSystemFileEntry.file(callback) → Promise. */
function fileOf(entry) {
  return new Promise((resolve, reject) => entry.file(resolve, reject));
}
