/* Unit tests for the pre-upload limit checks (issue #42).
 * Run: node --test "scripts/frontend/*.test.mjs" */

import assert from 'node:assert/strict';
import test from 'node:test';

import { NEAR_LIMIT_RATIO, exceedsLimit, isNearLimit } from '../../app/src/main/assets/js/limits.js';

const FIVE_GIB = 5 * 1024 * 1024 * 1024;

test('exceedsLimit: only strictly over the limit is rejected', () => {
  assert.equal(exceedsLimit(FIVE_GIB + 1, FIVE_GIB), true);
  // Boundary: exactly at the limit must pass (review of PR #66: `>` not `>=`)
  assert.equal(exceedsLimit(FIVE_GIB, FIVE_GIB), false);
  assert.equal(exceedsLimit(FIVE_GIB - 1, FIVE_GIB), false);
});

test('exceedsLimit: unknown limit never rejects — the server still enforces it', () => {
  assert.equal(exceedsLimit(FIVE_GIB + 1, null), false);
  assert.equal(exceedsLimit(FIVE_GIB + 1, undefined), false);
});

test('isNearLimit: the band between the ratio and the limit, both ends included', () => {
  const lower = Math.floor(FIVE_GIB * NEAR_LIMIT_RATIO) + 1;
  assert.equal(isNearLimit(lower, FIVE_GIB), true);
  assert.equal(isNearLimit(FIVE_GIB, FIVE_GIB), true);
  assert.equal(isNearLimit(lower - 1, FIVE_GIB), false);
  assert.equal(isNearLimit(FIVE_GIB + 1, FIVE_GIB), false);
  assert.equal(isNearLimit(FIVE_GIB, null), false);
});
