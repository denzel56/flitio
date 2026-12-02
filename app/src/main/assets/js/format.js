/* Human-readable formatting of plain numbers: sizes, speed, ETA, dates.
   Unit words come from the i18n dictionary, never hardcoded here. */

import { language, text } from './i18n.js';

/** Bytes → "1.5 GB" / "1,5 ГБ" with binary (1024) steps. */
export function formatSize(byteCount) {
  if (!Number.isFinite(byteCount) || byteCount < 0) {
    return '';
  }
  const units = text('units');
  let value = byteCount;
  let unitIndex = 0;
  while (value >= 1024 && unitIndex < units.length - 1) {
    value /= 1024;
    unitIndex += 1;
  }
  if (unitIndex === 0) {
    return Math.round(value) + ' ' + units[0];
  }
  const digits = value < 10 ? 1 : 0;
  const roundedValue = value.toFixed(digits).replace(/\.0$/, '');
  return roundedValue + ' ' + units[unitIndex];
}

/** Bytes per second → "8.1 MB/s" / "8,1 МБ/с". */
export function formatSpeed(bytesPerSecond) {
  return formatSize(bytesPerSecond) + text('per_second');
}

/** Remaining transfer time → "mm:ss" or "h:mm:ss". */
export function formatEta(totalBytes, loadedBytes, bytesPerSecond) {
  if (bytesPerSecond <= 0) {
    return '';
  }
  const remainingSeconds = Math.max(0, Math.round((totalBytes - loadedBytes) / bytesPerSecond));
  const hours = Math.floor(remainingSeconds / 3600);
  const minutes = Math.floor((remainingSeconds % 3600) / 60);
  const seconds = remainingSeconds % 60;
  const padNumber = (value) => String(value).padStart(2, '0');
  if (hours > 0) {
    return hours + ':' + padNumber(minutes) + ':' + padNumber(seconds);
  }
  return padNumber(minutes) + ':' + padNumber(seconds);
}

/** Epoch millis → locale date/time string; empty string when unparsable. */
export function formatDateTime(epochMillis) {
  try {
    const localeTag = language === 'ru' ? 'ru-RU' : 'en-US';
    return new Date(epochMillis).toLocaleString(localeTag);
  } catch {
    return '';
  }
}

/** Loaded/total → whole percent clamped to 0…100 (0 when total is unknown). */
export function progressPercent(loadedBytes, totalBytes) {
  if (!(totalBytes > 0)) {
    return 0;
  }
  return Math.min(100, Math.floor((loadedBytes * 100) / totalBytes));
}
