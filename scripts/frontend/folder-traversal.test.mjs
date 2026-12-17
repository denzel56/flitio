/* Unit tests for the folder traversal of issue #44 (webkitGetAsEntry → flat
 * list of {file, relativePath, rootName}).
 * Run: node --test "scripts/frontend/*.test.mjs" */

import assert from 'node:assert/strict';
import test from 'node:test';

import {
  collectDroppedFiles,
  MAX_FILES_PER_DROP,
} from '../../app/src/main/assets/js/folder-traversal.js';

function fileEntry(name) {
  const file = new File(['x'], name);
  return {
    isFile: true,
    isDirectory: false,
    name,
    file(resolve) {
      resolve(file);
    },
  };
}

/** Directory entry; `batch` > 0 delivers children in chunks (readEntries contract). */
function dirEntry(name, children, batch = 0) {
  return {
    isFile: false,
    isDirectory: true,
    name,
    createReader() {
      let delivered = 0;
      return {
        readEntries(resolve) {
          if (batch > 0) {
            const slice = children.slice(delivered, delivered + batch);
            delivered += slice.length;
            resolve(slice);
            return;
          }
          if (delivered === 0) {
            delivered = children.length;
            resolve(children);
            return;
          }
          resolve([]);
        },
      };
    },
  };
}

function transferOf(entries, { files = [], types = ['Files'], withEntryApi = true } = {}) {
  return {
    types,
    files,
    items: entries.map((entry) => ({
      kind: 'file',
      ...(withEntryApi ? { webkitGetAsEntry: () => entry } : {}),
    })),
  };
}

const shape = (result) => result.files.map((item) => [item.file.name, item.relativePath, item.rootName]);

test('plain file drops collect without a relative path', async () => {
  const first = new File(['a'], 'a.txt');
  const second = new File(['b'], 'b.txt');
  const result = await collectDroppedFiles({ items: [], files: [first, second], types: ['Files'] });

  assert.equal(result.error, null);
  assert.deepEqual(shape(result), [
    ['a.txt', '', ''],
    ['b.txt', '', ''],
  ]);
});

test('a dropped folder is walked recursively with the root folder kept', async () => {
  const folder = dirEntry('Аудиокниги', [
    fileEntry('01.mp3'),
    dirEntry('Книга 1', [fileEntry('02.mp3'), dirEntry('Disc 2', [fileEntry('03.mp3')])]),
  ]);
  const result = await collectDroppedFiles(transferOf([folder]));

  assert.equal(result.error, null);
  // The dropped root IS part of the path (owner decision 2026-12-17, reversing
  // the earlier strip): a flat folder would lose its name otherwise. `rootName`
  // is the first segment — it powers the queue summary row.
  assert.deepEqual(shape(result), [
    ['01.mp3', 'Аудиокниги', 'Аудиокниги'],
    ['02.mp3', 'Аудиокниги/Книга 1', 'Аудиокниги'],
    ['03.mp3', 'Аудиокниги/Книга 1/Disc 2', 'Аудиокниги'],
  ]);
});

test('readEntries batches are concatenated until an empty batch', async () => {
  const children = Array.from({ length: 250 }, (_, index) => fileEntry(`f${index}.bin`));
  const result = await collectDroppedFiles(transferOf([dirEntry('bulk', children, 100)]));

  assert.equal(result.error, null);
  assert.equal(result.files.length, 250);
  assert.equal(result.files[249].file.name, 'f249.bin');
});

test('a folder and a loose file can be dropped together', async () => {
  const result = await collectDroppedFiles(
    transferOf([dirEntry('Папка', [fileEntry('in.txt')]), fileEntry('loose.txt')]),
  );

  assert.equal(result.error, null);
  assert.deepEqual(shape(result), [
    ['in.txt', 'Папка', 'Папка'],
    ['loose.txt', '', ''],
  ]);
});

test('an empty folder reports empty_folder instead of uploading nothing', async () => {
  const result = await collectDroppedFiles(transferOf([dirEntry('Пустая', [])]));

  assert.deepEqual(result, { files: [], error: 'empty_folder' });
});

test(`exactly ${MAX_FILES_PER_DROP} files pass, one more reports too_many_files`, async () => {
  const atLimit = Array.from({ length: MAX_FILES_PER_DROP }, (_, index) => fileEntry(`f${index}.bin`));
  const ok = await collectDroppedFiles(transferOf([dirEntry('bulk', atLimit, 100)]));
  assert.equal(ok.error, null);
  assert.equal(ok.files.length, MAX_FILES_PER_DROP);

  const overLimit = [...atLimit, fileEntry('extra.bin')];
  const rejected = await collectDroppedFiles(transferOf([dirEntry('bulk', overLimit, 100)]));
  assert.deepEqual(rejected, { files: [], error: 'too_many_files' });
});

test('a browser without the entry API reports folders_unsupported', async () => {
  // Dropped folder: empty FileList and "Files" in types — never a network request
  const result = await collectDroppedFiles(transferOf([], { withEntryApi: false }));

  assert.deepEqual(result, { files: [], error: 'folders_unsupported' });
});

test('without the entry API real files still upload, pseudo-files do not', async () => {
  const real = new File(['a'], 'a.txt');
  const pseudoFolder = { name: 'Папка', size: undefined };
  const result = await collectDroppedFiles(
    transferOf([], { withEntryApi: false, files: [pseudoFolder, real] }),
  );

  assert.equal(result.error, null);
  assert.deepEqual(shape(result), [['a.txt', '', '']]);
});

test('a null entry falls back to the plain file list', async () => {
  const real = new File(['a'], 'a.txt');
  const transfer = {
    types: ['Files'],
    files: [real],
    items: [{ kind: 'file', webkitGetAsEntry: () => null }],
  };
  const result = await collectDroppedFiles(transfer);

  assert.equal(result.error, null);
  assert.deepEqual(shape(result), [['a.txt', '', '']]);
});

test('a drop without files at all is a no-op', async () => {
  const result = await collectDroppedFiles({ items: [], files: [], types: [] });

  assert.deepEqual(result, { files: [], error: null });
});
