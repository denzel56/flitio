/* Unit tests for the pure formatting helpers (review of PR #24).
 * Run: node --test "scripts/frontend/*.test.mjs"  (no build step; assets/js/package.json
 * marks the browser modules as ESM so Node can import them as-is). */

import assert from 'node:assert/strict';
import test from 'node:test';

import { formatEta, formatSize, formatSpeed, progressPercent } from '../../app/src/main/assets/js/format.js';
import { text } from '../../app/src/main/assets/js/i18n.js';

/* Expectations are built from the same dictionary so the suite passes on any
   machine locale — the logic under test is the unit stepping and rounding. */
const units = text('units');

test('formatSize steps through binary units', () => {
  assert.equal(formatSize(0), `0 ${units[0]}`);
  assert.equal(formatSize(1023), `1023 ${units[0]}`);
  assert.equal(formatSize(1024), `1 ${units[1]}`);
  assert.equal(formatSize(1536), `1.5 ${units[1]}`);
});

test('formatSize rejects values that are not byte counts', () => {
  assert.equal(formatSize(-1), '');
  assert.equal(formatSize(Number.NaN), '');
  assert.equal(formatSize(Number.POSITIVE_INFINITY), '');
});

test('formatSpeed appends the localized per-second unit', () => {
  assert.equal(formatSpeed(0), `0 ${units[0]}${text('per_second')}`);
});

test('formatEta needs a positive speed', () => {
  assert.equal(formatEta(1000, 0, 0), '');
  assert.equal(formatEta(1000, 0, 100), '00:10');
});

test('progressPercent guards an unknown total', () => {
  assert.equal(progressPercent(1, 0), 0);
  assert.equal(progressPercent(50, 100), 50);
  assert.equal(progressPercent(200, 100), 100);
});
