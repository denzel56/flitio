/**
 * Browser file-list UI (issue #69): the page shows only phone→PC files under
 * the heading «Полученные» — the «На телефон» block and the «Все файлы»
 * section title are gone, while GET /files still returns both arrays.
 * Plain regex assertions over the markup, like a11y.test.mjs — no DOM needed.
 *
 * Run: node --test "scripts/frontend/*.test.mjs"
 */
import assert from 'node:assert/strict';
import test from 'node:test';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..', '..');
const assets = join(root, 'app/src/main/assets');
const html = readFileSync(join(assets, 'index.html'), 'utf8');
const i18n = readFileSync(join(assets, 'js/i18n.js'), 'utf8');
const filesJs = readFileSync(join(assets, 'js/files.js'), 'utf8');

test('page has no «На телефон» block and no «Все файлы» title', () => {
  assert.doesNotMatch(html, /id="incoming-group"/);
  assert.doesNotMatch(html, /data-i18n="incoming_group"/);
  assert.doesNotMatch(html, /data-i18n="files_title"/);
});

test('received files are the section heading (h2, data-i18n=outgoing_group)', () => {
  const group = html.match(/<div[^>]*id="outgoing-group"[^>]*>[\s\S]*?<\/div>/);
  assert.ok(group, '#outgoing-group exists');
  assert.match(group[0], /<h2[^>]*data-i18n="outgoing_group"/);
});

test('i18n: outgoing_group is «Полученные»/«Received», removed keys are gone (RU + EN)', () => {
  assert.match(i18n, /outgoing_group: 'Полученные'/);
  assert.match(i18n, /outgoing_group: 'Received'/);
  assert.doesNotMatch(i18n, /incoming_group:/);
  assert.doesNotMatch(i18n, /files_title:/);
});

test('files.js never renders the incoming[] array', () => {
  assert.doesNotMatch(filesJs, /#incoming-/);
  assert.doesNotMatch(filesJs, /incomingList|incomingGroup/);
  assert.match(filesJs, /fileList\.outgoing/);
});
