/* Unit tests for the error-code → text mapping (review of PR #24).
 * Run: node --test "scripts/frontend/*.test.mjs" */

import assert from 'node:assert/strict';
import test from 'node:test';

import { errorMessage, parseErrorPayload } from '../../app/src/main/assets/js/errors.js';
import { ERROR_TEXT, language, text } from '../../app/src/main/assets/js/i18n.js';

test('parseErrorPayload reads the spec #1 error body', () => {
  assert.deepEqual(parseErrorPayload('{"error":"not_found"}'), { error: 'not_found' });
});

test('parseErrorPayload returns null for anything else', () => {
  assert.equal(parseErrorPayload('not json'), null);
  assert.equal(parseErrorPayload('{"message":"free text"}'), null);
  assert.equal(parseErrorPayload(''), null);
});

test('unknown and missing codes fall back to the generic text', () => {
  const fallback = ERROR_TEXT[language]._fallback;
  assert.equal(errorMessage('brand_new_code', null), fallback);
  assert.equal(errorMessage(null, null), fallback);
});

test('numeric data from the response is appended as data', () => {
  const message = errorMessage('file_too_large', { limit_bytes: 2147483648 });
  assert.ok(message.startsWith(ERROR_TEXT[language].file_too_large));
  assert.ok(message.includes(text('limit_label')));
});

test('non-numeric fields of the response never reach the message', () => {
  /* Spec #1: values are data, not sentences — a name/path from the server
     must not be glued into user-facing text. */
  const message = errorMessage('bad_request', { name: 'file', path: '/secret' });
  assert.equal(message, ERROR_TEXT[language].bad_request);
});

test('RU and EN dictionaries carry the same keys', () => {
  assert.deepEqual(Object.keys(ERROR_TEXT.ru).sort(), Object.keys(ERROR_TEXT.en).sort());
});
