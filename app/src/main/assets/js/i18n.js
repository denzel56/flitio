/* i18n — every user-visible string lives on the page (spec #1: the server
 * returns machine codes only, the client maps them to text).
 *
 * TODO(ru): strings marked below are NOT verbatim from spec #1 /
 * about-app.md (the spec does not define them) — owner review
 * requested per AGENTS.md language policy. Unmarked RU strings are
 * taken from spec #1 / strings.xml as-is.
 */

const preferredLanguage = (navigator.languages && navigator.languages[0]) || navigator.language || 'en';
export const language = preferredLanguage.toLowerCase().indexOf('ru') === 0 ? 'ru' : 'en';

const TEXT = {
  ru: {
    status_running: 'dconnect работает',
    status_waiting: 'Ожидание телефона…',
    address_label: 'Адрес:',
    copy_address: 'Копировать',
    address_copied: 'Скопировано', /* TODO(ru) */
    copy_failed: 'Не удалось скопировать', /* TODO(ru) */
    drop_here: 'Перетащите файлы сюда', /* TODO(ru) */
    drop_release: 'Отпустите файлы, чтобы загрузить', /* TODO(ru) */
    pick_files: 'Выбрать файлы', /* TODO(ru) */
    queue_title: 'Очередь загрузки', /* TODO(ru) */
    waiting_title: 'Ожидание телефона…',
    waiting_hint: 'Откройте приложение на телефоне — вкладка подключится сама.', /* TODO(ru) */
    files_title: 'Все файлы', /* TODO(ru) */
    incoming_group: 'На телефон',
    outgoing_group: 'С телефона',
    no_files: 'Нет файлов',
    no_files_description: 'Перетащите файлы с ПК или выберите файл с телефона',
    download: 'Скачать',
    delete_from_list: 'Удалить из списка',
    state_waiting: 'Ожидание',
    state_uploading: 'Загрузка',
    state_done: 'Готово', /* TODO(ru) */
    state_error: 'Ошибка',
    retry: 'Повторить',
    remove_item: 'Убрать из очереди', /* TODO(ru) */
    network_warning: 'Открыто всем в вашей Wi-Fi сети. Не используйте в публичных сетях.',
    limit_label: 'лимит', /* TODO(ru) */
    available_label: 'доступно', /* TODO(ru) */
    per_second: '/с', /* TODO(ru) */
    units: ['Б', 'КБ', 'МБ', 'ГБ', 'ТБ'], /* TODO(ru) */
  },
  en: {
    status_running: 'dconnect is running',
    status_waiting: 'Waiting for phone…',
    address_label: 'Address:',
    copy_address: 'Copy',
    address_copied: 'Copied',
    copy_failed: 'Copy failed',
    drop_here: 'Drop files here',
    drop_release: 'Release to upload',
    pick_files: 'Choose files',
    queue_title: 'Upload queue',
    waiting_title: 'Waiting for phone…',
    waiting_hint: 'Open the app on the phone — this tab will reconnect on its own.',
    files_title: 'All files',
    incoming_group: 'To phone',
    outgoing_group: 'From phone',
    no_files: 'No files',
    no_files_description: 'Drag files from PC or select from phone',
    download: 'Download',
    delete_from_list: 'Delete from list',
    state_waiting: 'Waiting',
    state_uploading: 'Uploading',
    state_done: 'Done',
    state_error: 'Error',
    retry: 'Retry',
    remove_item: 'Remove from queue',
    network_warning: 'Open to all in your Wi-Fi network. Do not use in public networks.',
    limit_label: 'limit',
    available_label: 'available',
    per_second: '/s',
    units: ['B', 'KB', 'MB', 'GB', 'TB'],
  },
};

/* code -> text dictionary (spec #1 error table). `network_error` is a
   client-side code for a lost connection; `_fallback` covers any code this
   page does not know yet, so a new server code never breaks a cached tab. */
export const ERROR_TEXT = {
  ru: {
    bad_request: 'Некорректный запрос', /* TODO(ru) */
    not_found: 'Файл не найден', /* TODO(ru) */
    forbidden_host: 'Доступ запрещён', /* TODO(ru) */
    forbidden_origin: 'Доступ запрещён', /* TODO(ru) */
    file_too_large: 'Файл больше лимита', /* TODO(ru) */
    no_space: 'Недостаточно места на телефоне', /* TODO(ru) */
    storage_unavailable: 'Хранилище телефона недоступно', /* TODO(ru) */
    internal_error: 'Внутренняя ошибка сервера', /* TODO(ru) */
    network_error: 'Нет связи с телефоном', /* TODO(ru) */
    _fallback: 'Не удалось выполнить операцию',
  },
  en: {
    bad_request: 'Bad request',
    not_found: 'File not found',
    forbidden_host: 'Access denied',
    forbidden_origin: 'Access denied',
    file_too_large: 'File exceeds the limit',
    no_space: 'Not enough space on the phone',
    storage_unavailable: 'Phone storage unavailable',
    internal_error: 'Server error',
    network_error: 'No connection to the phone',
    _fallback: 'Could not complete the operation',
  },
};

/** Translated text for a dictionary key in the active language. */
export function text(key) {
  return TEXT[language][key];
}

/** Fill every static element marked with data-i18n; sets <html lang>. */
export function applyStaticLanguage() {
  document.documentElement.lang = language;
  for (const element of document.querySelectorAll('[data-i18n]')) {
    element.textContent = text(element.dataset.i18n);
  }
}
