/* i18n — every user-visible string lives on the page (spec #1: the server
 * returns machine codes only, the client maps them to text).
 * RU + EN are both mandatory; the RU wording was approved in the PR #24
 * review (including the error dictionary). */

/* globalThis keeps the module importable in Node (tests): older runtimes
   have no `navigator` at all, Node may have one without `language`. */
const preferredLanguage = globalThis.navigator?.languages?.[0] ?? globalThis.navigator?.language ?? 'en';
export const language = preferredLanguage.toLowerCase().startsWith('ru') ? 'ru' : 'en';

const TEXT = {
  ru: {
    status_running: 'Flitio работает',
    status_waiting: 'Ожидание телефона…',
    address_label: 'Адрес:',
    copy_address: 'Копировать',
    address_copied: 'Скопировано',
    copy_failed: 'Не удалось скопировать',
    drop_here: 'Перетащите файлы или папку сюда',
    drop_release: 'Отпустите файлы или папку, чтобы загрузить',
    pick_files: 'Выбрать файлы',
    queue_title: 'Очередь загрузки',
    waiting_title: 'Ожидание телефона…',
    waiting_hint: 'Откройте приложение на телефоне — вкладка подключится сама.',
    files_title: 'Все файлы',
    incoming_group: 'На телефон',
    outgoing_group: 'С телефона',
    no_files: 'Нет файлов',
    no_files_description: 'Перетащите файлы или папку с ПК, либо выберите файл с телефона',
    download: 'Скачать',
    delete_from_list: 'Удалить из списка',
    state_waiting: 'Ожидание',
    state_uploading: 'Загрузка',
    state_done: 'Готово',
    state_error: 'Ошибка',
    retry: 'Повторить',
    remove_item: 'Убрать из очереди',
    cancel_upload: 'Отменить загрузку',
    network_warning: 'Открыто всем в вашей Wi-Fi сети. Не используйте в публичных сетях.',
    near_limit_warning: 'почти лимит',
    limit_label: 'лимит',
    available_label: 'доступно',
    per_second: '/с',
    units: ['Б', 'КБ', 'МБ', 'ГБ', 'ТБ'],
  },
  en: {
    status_running: 'Flitio is running',
    status_waiting: 'Waiting for phone…',
    address_label: 'Address:',
    copy_address: 'Copy',
    address_copied: 'Copied',
    copy_failed: 'Copy failed',
    drop_here: 'Drop files or a folder here',
    drop_release: 'Release to upload',
    pick_files: 'Choose files',
    queue_title: 'Upload queue',
    waiting_title: 'Waiting for phone…',
    waiting_hint: 'Open the app on the phone — this tab will reconnect on its own.',
    files_title: 'All files',
    incoming_group: 'To phone',
    outgoing_group: 'From phone',
    no_files: 'No files',
    no_files_description: 'Drag files or a folder from PC or select from phone',
    download: 'Download',
    delete_from_list: 'Delete from list',
    state_waiting: 'Waiting',
    state_uploading: 'Uploading',
    state_done: 'Done',
    state_error: 'Error',
    retry: 'Retry',
    remove_item: 'Remove from queue',
    cancel_upload: 'Cancel upload',
    network_warning: 'Open to all in your Wi-Fi network. Do not use in public networks.',
    near_limit_warning: 'near the limit',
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
    bad_request: 'Некорректный запрос',
    not_found: 'Файл не найден',
    forbidden_host: 'Доступ запрещён',
    forbidden_origin: 'Доступ запрещён',
    file_too_large: 'Файл больше лимита',
    no_space: 'Недостаточно места на телефоне',
    storage_unavailable: 'Хранилище телефона недоступно',
    internal_error: 'Ошибка на телефоне',
    network_error: 'Нет связи с телефоном',
    folders_unsupported: 'Папки не поддерживаются этим браузером — перетащите файлы',
    empty_folder: 'Папка пуста — нечего загружать',
    too_many_files: 'Слишком много файлов в папке — загрузка отменена',
    invalid_path: 'Недопустимый путь к файлу',
    path_too_long: 'Слишком длинный путь к файлу',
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
    internal_error: 'Error on the phone',
    network_error: 'No connection to the phone',
    folders_unsupported: 'Folders are not supported by this browser — drop files instead',
    empty_folder: 'The folder is empty — nothing to upload',
    too_many_files: 'Too many files in the folder — upload cancelled',
    invalid_path: 'Invalid file path',
    path_too_long: 'File path is too long',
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
