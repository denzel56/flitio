/* Machine error codes → user text. Spec #1: the server answers with
   {"error":"<snake_case>"} only; this page owns every human sentence. */

import { ERROR_TEXT, language, text } from './i18n.js';
import { formatSize } from './format.js';

/** Parsed error body, or null when the response is not the spec #1 JSON. */
export function parseErrorPayload(responseText) {
  try {
    const payload = JSON.parse(responseText);
    if (payload && typeof payload.error === 'string') {
      return payload;
    }
  } catch {
    /* not JSON — the caller falls back to the generic text */
  }
  return null;
}

/* Error message = dictionary text for the code + numeric data from the
   response. Never a sentence built from server strings (spec #1). */
export function errorMessage(code, payload) {
  const dictionary = ERROR_TEXT[language];
  const parts = [(code && dictionary[code]) || dictionary._fallback];
  if (payload) {
    if (typeof payload.limit_bytes === 'number') {
      parts.push(`${text('limit_label')}: ${formatSize(payload.limit_bytes)}`);
    }
    if (typeof payload.available_bytes === 'number') {
      parts.push(`${text('available_label')}: ${formatSize(payload.available_bytes)}`);
    }
  }
  return parts.join(' · ');
}
