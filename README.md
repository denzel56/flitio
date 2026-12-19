# flitio

Android-приложение для передачи файлов между телефоном и любым компьютером в одной
локальной сети: телефон поднимает локальный **HTTPS**-сервер (самоподписанный
сертификат, issue #45), на компьютере открывается
**обычный браузер** — на ПК ничего не устанавливается. Продуктовая спека — issue
[#1](https://github.com/denzel56/dconnect/issues/1), саммари — `about-app.md`.

## Сборка и проверка

```bash
./gradlew :app:assembleDebug        # сборка
./gradlew :app:lintVitalRelease     # lint, 0 errors (обязательно для PR)
./gradlew :app:testDebugUnitTest    # unit-тесты
bash scripts/smoke-test.sh          # e2e через adb forward + curl
node --test "scripts/frontend/*.test.mjs"   # тесты фронтенда (Node 18+)
```

Страница фронтенда открывается только через сервер: `adb forward tcp:<PORT> tcp:<PORT>`
→ `https://127.0.0.1:<PORT>/` — порт случайный при установке (issue #49), его видно
в UI и в выводе `bash scripts/smoke-test.sh` (читает из prefs, либо задайте
`DCONNECT_PORT`). Сертификат самоподписанный: при первом открытии браузер
предупредит — это ожидаемо, нажмите «Дополнительно» → «Перейти»; smoke-скрипт
ходит с `curl -k`. Старые вкладки `http://…` на том же порту получают `301`
на `https://…` (issue #45). Файл `index.html` с диска не открывать — ES-модули и
`fetch` из `file://` не работают.

## Структура

```
app/src/main/kotlin/com/flitio/     server/ storage/ network/ ui/
app/src/main/assets/                index.html, styles.css, js/*.js (без сборки)
scripts/                            smoke-test.sh, frontend/*.test.mjs
docs/                               история задач (docs/history/)
```

Детальная структура и правила — в `AGENTS.md`.

## Версии

Источник каждой версии — context7 (документация) + резолв (`./gradlew :app:dependencies`),
issue #28 §6.

| Компонент | Версия | Источник / примечание |
|---|---|---|
| Gradle | 9.8.0 | тулчейн владельца |
| Kotlin (проекта) | 2.4.10 | `libs.versions.toml` |
| AGP | 9.4.1 | совместим с Gradle 9.8.0 |
| **minSdk** | **31** (Android 12) | устройство владельца, спека #1 / issue #28 §1 |
| **targetSdk** | **37** | owner, PR #29 (комментарий к ревью): UI готов к edge-to-edge, поднять дешевле, чем после #16 |
| **compileSdk** | **37** (minorApiLevel 2) | SDK 37 установлен владельцем (PR #29); compose 1.13.x требует 37.1+. **`compileSdk ≥ targetSdk` — осознанно**: API 37 доступен для компиляции, поведение целевое. |
| Compose BOM | 2026.12.00 | context7: последний стабильный (`ui 1.13.1`, `material3 1.5.0`); compose 1.13.x требует `compileSdk 37.1+` — подтверждено `checkDebugAarMetadata` (для BOM < 2026.08 хватало `compileSdk 36`) |
| activity-compose | 1.13.0 | context7: последний стабильный `androidx.activity`; BOM его **не** управляет (в таблице BOM нет `androidx.activity`), поэтому версия задана явно в `libs.versions.toml` |
| Ktor | 3.6.2 | context7: последний стабильный 3.x (CHANGELOG 25.11.2026); движок **CIO** — HTTPS он не поддерживает, TLS терминирует собственный `TlsTerminator` перед ним (issue #45) |
| desugar | 2.0.4 | нужен при `minSdk < 35` |
| junit / robolectric / androidx.test | 4.13.2 / 4.18.1 / 1.5.0 | тестовый стек |

## Смена бренда (issue #46)

Приложение переименовано: **dconnect → flitio** (имя, иконка, `app_name`,
страница браузера). mDNS-адрес теперь **`flitio-<id>.local`** — старые
сохранённые вкладки ПК с `dconnect-<id>.local` больше не резолвятся:
одноразовый разрыв, объявить в релиз-ноутах. `applicationId` изменён
(`com.dconnect` → `com.flitio`, issue #51): установка «поверх» старой
версии невозможна, старое приложение нужно удалить. Папка на диске тоже
переименована: **`Download/dconnect/` → `Download/flitio/`** без миграции
(пользователей ещё нет) — старые файлы остаются на месте и не попадают
в новый список.

## Статус

MVP-критерий: открыть приложение → открыть сохранённую вкладку → перетащить файл.
Задачи ведутся по issue; рефакторинг после первых семи задач — issue #28.
