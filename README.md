# flitio

[![English](https://img.shields.io/badge/%F0%9F%8C%90-English-6C8EF5)](#english) [![Русский](https://img.shields.io/badge/%F0%9F%8C%90-%D0%A0%D1%83%D1%81%D1%81%D0%BA%D0%B8%D0%B9-6C8EF5)](#русский)

**flitio** — Android-приложение для передачи файлов между телефоном и любым
компьютером в одной локальной сети. Телефон поднимает локальный **HTTPS**-сервер
(самоподписанный сертификат), на компьютере открывается **обычный браузер** —
на ПК ничего не устанавливается. Без аккаунтов, облака и интернета.

**flitio** is an Android app for sending files between your phone and any
computer on the same local network. The phone runs a local **HTTPS** server
(self-signed certificate); the computer just opens a **regular browser** —
nothing is installed on the PC. No accounts, no cloud, no internet required.

---

## English

### Use it

1. Install the APK (Android 12+) from the [latest release](https://github.com/denzel56/flitio/releases/latest) and open flitio — the server starts by itself.
2. On the computer, open the address shown in the app, e.g. `https://flitio-k7m2.local:27345`.
3. First open: the browser warns about the self-signed certificate — this is expected: **Advanced → Proceed**.
4. Drag & drop files onto the page (computer → phone), or add files in the app and download them in the browser (phone → computer).

Files land in `Download/flitio/` and survive app removal. The app **never deletes your files** — "remove from list" only hides the entry.

Product spec: issue [#1](https://github.com/denzel56/flitio/issues/1) · summary: [`about-app.md`](about-app.md).

### Build and check

```bash
./gradlew :app:assembleDebug        # build
./gradlew :app:lintVitalRelease     # lint, 0 errors (required for PRs)
./gradlew :app:testDebugUnitTest    # unit tests
bash scripts/smoke-test.sh          # e2e via adb forward + curl
node --test "scripts/frontend/*.test.mjs"   # frontend tests (Node 18+)
```

The page opens only through the server: `adb forward tcp:<PORT> tcp:<PORT>` → `https://127.0.0.1:<PORT>/`. The port is random on first install (issue #49) — it is shown in the app and in the `smoke-test.sh` output (or set `DCONNECT_PORT`). The certificate is self-signed: the first open shows a browser warning (expected — **Advanced → Proceed**), and `smoke-test.sh` runs with `curl -k`. Old `http://…` tabs on the same port get a `301` to `https://…` (issue #45). Do not open `index.html` from disk — ES modules and `fetch` do not work over `file://`.

### Structure

```text
app/src/main/kotlin/com/flitio/     server/ storage/ network/ ui/
app/src/main/assets/                index.html, styles.css, js/*.js (no build step)
scripts/                            smoke-test.sh, frontend/*.test.mjs
docs/                               task history (docs/history/)
```

### Versions

Source for every version: context7 (docs) + resolve (`./gradlew :app:dependencies`), issue #28 §6.

| Component | Version | Notes |
| --- | --- | --- |
| Gradle | 9.8.0 | owner's toolchain |
| Kotlin (project) | 2.4.10 | `libs.versions.toml` |
| AGP | 9.4.1 | compatible with Gradle 9.8.0 |
| **minSdk** | **31** (Android 12) | owner's device, spec #1 / issue #28 §1 |
| **targetSdk** | **37** | PR #29: UI is edge-to-edge ready — cheaper to raise now than after #16 |
| **compileSdk** | **37** (minorApiLevel 2) | Compose 1.13.x requires 37.1+. `compileSdk ≥ targetSdk` is deliberate: API 37 is available at build time, runtime behavior is the target one |
| Compose BOM | 2026.12.00 | latest stable (`ui 1.13.1`, `material3 1.5.0`); 37.1+ confirmed by `checkDebugAarMetadata` |
| activity-compose | 1.13.0 | not managed by the BOM — pinned explicitly in `libs.versions.toml` |
| Ktor | 3.6.2 | latest stable 3.x; engine **CIO** (no HTTPS) — TLS is terminated by the built-in `TlsTerminator` (issue #45) |
| desugar | 2.0.4 | needed for `minSdk < 35` |
| junit / robolectric / androidx.test | 4.13.2 / 4.18.1 / 1.5.0 | test stack |

### Release build

Release builds are signed with a private key. Key files never enter git (`.gitignore`: `*.jks`, `*.keystore`, `keystore.properties`).

**One time — generate a keystore:**

```bash
keytool -genkeypair -v \
  -keystore flitio-release.jks \
  -alias flitio \
  -keyalg RSA -keysize 4096 -validity 10000 \
  -storetype JKS
```

Use long random passwords and keep them in a password manager (without the password you can never update the app again). The Distinguished Name can be anything — it does not affect signature validation.

> JKS is deprecated — `keytool` will warn. Optional migration to PKCS12:
> `keytool -importkeystore -srckeystore flitio-release.jks -destkeystore flitio-release.jks -deststoretype pkcs12`.

**`keystore.properties` in the project root:**

```properties
storeFile=flitio-release.jks
storePassword=<keystore password>
keyAlias=flitio
keyPassword=<key password>
```

**Build and verify:**

```bash
./gradlew :app:assembleRelease
apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk
```

`apksigner` lives in the Android SDK: `$ANDROID_HOME/build-tools/<version>/apksigner.bat` (`apksigner.bat`, not `apksigner`, in Git Bash). The fingerprint is the `Signer #1 certificate SHA-256 digest` line.

Without `keystore.properties` the release build **fails** with a clear message (`Release signing not configured: …`); `assembleDebug` builds as usual.

Installing a signed build (a debug build does **not** update over it):

```bash
adb uninstall com.flitio
adb install app/build/outputs/apk/release/app-release.apk
```

Signing certificate fingerprint (SHA-256):

```text
bee2140c6f35860206d4d2bca593d5dd5399047fcb827565e30956c8bf1968e3
```

### Status

MVP criterion: open the app → open the saved tab → drop a file. Work is tracked in issues.

[![🇷🇺 Перейти на русский](https://img.shields.io/badge/%F0%9F%8C%90-%D0%A0%D1%83%D1%81%D1%81%D0%BA%D0%B8%D0%B9-6C8EF5)](#русский)

---

## Русский

### Как пользоваться

1. Установите APK (Android 12+) из [последнего релиза](https://github.com/denzel56/flitio/releases/latest) и откройте flitio — сервер поднимется сам.
2. На компьютере откройте адрес, который показано в приложении, например `https://flitio-k7m2.local:27345`.
3. При первом открытии браузер предупредит о самоподписанном сертификате — это ожидаемо: **«Дополнительно» → «Перейти»**.
4. Перетащите файлы на страницу (компьютер → телефон) или добавьте файлы в приложении и скачайте их в браузере (телефон → компьютер).

Файлы попадают в `Download/flitio/` и переживают удаление приложения. Приложение **никогда не удаляет ваши файлы** — «убрать из списка» прячет только запись в списке.

Продуктовая спека: issue [#1](https://github.com/denzel56/flitio/issues/1) · саммари: [`about-app.md`](about-app.md).

### Сборка и проверки

```bash
./gradlew :app:assembleDebug        # сборка
./gradlew :app:lintVitalRelease     # lint, 0 errors (обязательно для PR)
./gradlew :app:testDebugUnitTest    # unit-тесты
bash scripts/smoke-test.sh          # e2e через adb forward + curl
node --test "scripts/frontend/*.test.mjs"   # тесты фронтенда (Node 18+)
```

Страница открывается только через сервер: `adb forward tcp:<PORT> tcp:<PORT>` → `https://127.0.0.1:<PORT>/`. Порт случайный при первой установке (issue #49) — он виден в приложении и в выводе `smoke-test.sh` (либо задайте `DCONNECT_PORT`). Сертификат самоподписанный: при первом открытии браузер предупредит — это ожидаемо, нажмите **«Дополнительно» → «Перейти»**; `smoke-test.sh` ходит с `curl -k`. Старые вкладки `http://…` на том же порту получают `301` на `https://…` (issue #45). Файл `index.html` с диска не открывать — ES-модули и `fetch` из `file://` не работают.

### Структура

```text
app/src/main/kotlin/com/flitio/     server/ storage/ network/ ui/
app/src/main/assets/                index.html, styles.css, js/*.js (без сборки)
scripts/                            smoke-test.sh, frontend/*.test.mjs
docs/                               история задач (docs/history/)
```

### Версии

Источник каждой версии — context7 (документация) + резолв (`./gradlew :app:dependencies`), issue #28 §6.

| Компонент | Версия | Источник / примечание |
| --- | --- | --- |
| Gradle | 9.8.0 | тулчейн владельца |
| Kotlin (проекта) | 2.4.10 | `libs.versions.toml` |
| AGP | 9.4.1 | совместим с Gradle 9.8.0 |
| **minSdk** | **31** (Android 12) | устройство владельца, спека #1 / issue #28 §1 |
| **targetSdk** | **37** | PR #29: UI готов к edge-to-edge, поднять дешевле, чем после #16 |
| **compileSdk** | **37** (minorApiLevel 2) | compose 1.13.x требует 37.1+. **`compileSdk ≥ targetSdk` — осознанно**: API 37 доступен для компиляции, поведение целевое |
| Compose BOM | 2026.12.00 | последний стабильный (`ui 1.13.1`, `material3 1.5.0`); 37.1+ подтверждено `checkDebugAarMetadata` |
| activity-compose | 1.13.0 | BOM его **не** управляет — версия задана явно в `libs.versions.toml` |
| Ktor | 3.6.2 | последний стабильный 3.x; движок **CIO** (HTTPS не поддерживает) — TLS терминирует собственный `TlsTerminator` (issue #45) |
| desugar | 2.0.4 | нужен при `minSdk < 35` |
| junit / robolectric / androidx.test | 4.13.2 / 4.18.1 / 1.5.0 | тестовый стек |

### Сборка для релиза (issue #80)

Релизная сборка подписывается собственным ключом. Файлы ключа в git не попадают (`.gitignore`: `*.jks`, `*.keystore`, `keystore.properties`).

**Один раз — сгенерировать keystore:**

```bash
keytool -genkeypair -v \
  -keystore flitio-release.jks \
  -alias flitio \
  -keyalg RSA -keysize 4096 -validity 10000 \
  -storetype JKS
```

Пароли — длинные и рандомные, хранить в менеджере паролей (без пароля и keystore обновить приложение больше не получится). Distinguished Name — что угодно (на валидацию подписи не влияет).

> JKS устарел — `keytool` предупредит. Переход на PKCS12 (опционально):
> `keytool -importkeystore -srckeystore flitio-release.jks -destkeystore flitio-release.jks -deststoretype pkcs12`.

**`keystore.properties` в корне проекта:**

```properties
storeFile=flitio-release.jks
storePassword=<пароль keystore>
keyAlias=flitio
keyPassword=<пароль ключа>
```

**Сборка и проверка:**

```bash
./gradlew :app:assembleRelease
apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk
```

`apksigner` лежит в Android SDK: `$ANDROID_HOME/build-tools/<версия>/apksigner.bat`
(в Git Bash — `apksigner.bat`, не `apksigner`). Отпечаток — строка
`Signer #1 certificate SHA-256 digest`.

Без `keystore.properties` release-сборка **падает** с понятным сообщением
(«Release signing not configured: …»); `assembleDebug` собирается как обычно.

Установка подписанной сборки (debug-версия «поверх» не обновляется):

```bash
adb uninstall com.flitio
adb install app/build/outputs/apk/release/app-release.apk
```

Отпечаток сертификата подписи (SHA-256):

```text
bee2140c6f35860206d4d2bca593d5dd5399047fcb827565e30956c8bf1968e3
```

### Статус

MVP-критерий: открыть приложение → открыть сохранённую вкладку → перетащить файл.
Задачи ведутся по issue.

[![🇬🇧 Перейти на English](https://img.shields.io/badge/%F0%9F%8C%90-English-6C8EF5)](#english)
