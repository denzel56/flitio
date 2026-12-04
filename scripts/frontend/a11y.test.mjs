/**
 * Accessibility checks for index.html (issue #28 §7 — «проверить навигацию с
 * клавиатуры и статус-сообщения»). Plain regex assertions over the markup: no
 * DOM dependency, runs in CI next to the other frontend tests.
 *
 * Run: node --test "scripts/frontend/*.test.mjs"
 */
import assert from 'node:assert/strict';
import test from 'node:test';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..', '..');
const html = readFileSync(join(root, 'app/src/main/assets/index.html'), 'utf8');

/** Attributes of the element with the given id — the opening tag only. */
function tagWithId(id) {
  const match = html.match(new RegExp(`<[^>]*id="${id}"[^>]*>`));
  assert.ok(match, `element #${id} exists`);
  return match[0];
}

test('page declares its language', () => {
  assert.match(html, /<html[^>]*\blang="/);
});

test('connection status is announced politely (aria-live)', () => {
  const pill = tagWithId('status-pill');
  assert.match(pill, /role="status"/);
  assert.match(pill, /aria-live="polite"/);
  // The dot is decorative — hidden from screen readers (child element).
  assert.match(html, /<span class="dot" aria-hidden="true"><\/span>/);
});

test('upload/waiting errors are announced via role=alert', () => {
  assert.match(tagWithId('waiting-error'), /role="alert"/);
});

test('drop zone is a labelled region and hides its visual overlay', () => {
  const zone = tagWithId('drop-zone');
  assert.match(zone, /role="region"/);
  // aria-labelledby must point at an element that actually exists — resolve
  // the referenced id instead of asserting the class name (PR #29 review, 2).
  const labelledBy = zone.match(/aria-labelledby="([^"]+)"/);
  assert.ok(labelledBy, 'drop-zone has aria-labelledby');
  tagWithId(labelledBy[1]); // asserts existence, fails when the id is missing
  assert.match(tagWithId('drop-overlay'), /aria-hidden="true"/);
});

test('keyboard path: every control is a real button; the hidden file input is reached through pick-button', () => {
  assert.match(tagWithId('pick-button'), /<button[^>]*type="button"/);
  assert.match(tagWithId('copy-button'), /<button[^>]*type="button"/);
  assert.match(tagWithId('file-input'), /type="file"[^>]*\bhidden\b/);
  // The button comes before the input in the DOM order it opens.
  assert.ok(
    html.indexOf('id="pick-button"') < html.indexOf('id="file-input"'),
    'pick-button precedes the hidden file-input',
  );
  // No positive tabindex anywhere: natural DOM order == tab order.
  assert.doesNotMatch(html, /tabindex="\+?\d/);
});

test('toast (live region) keeps its label and labelled close button', () => {
  const toast = html.match(/<div[^>]*id="toast"[^>]*>/);
  assert.ok(toast);
  assert.match(toast[0], /role="status"/);
  assert.match(toast[0], /aria-live="polite"/);
  assert.match(tagWithId('toast-close'), /aria-label="/);
});
