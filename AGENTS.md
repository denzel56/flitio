# AGENTS.md — dconnect

Правила работы агентов в репозитории. Источник истины по продукту — спека **[#1](https://github.com/denzel56/dconnect/issues/1)** и `about-app.md`. Если код и документы расходятся, а спека молчит — **сначала спросить, потом делать**.

## Project Overview

**dconnect** — Android-приложение для передачи файлов между телефоном и любым компьютером в одной локальной сети.

- Телефон поднимает локальный HTTP-сервер → компьютер подключается через **обычный браузер**.
- На компьютер **ничего не устанавливается** — это главный принцип продукта, не компромисс.
- Без аккаунтов, облака, десктоп-клиента, аналитики.
- MVP-критерий: открыл приложение → открыл сохранённую вкладку → перетащил файл.

### Что нельзя нарушать никогда

| Правило | Почему |
|---|---|
| **Приложение не удаляет файлы пользователя** — ни в UI, ни через HTTP | Файлы в `Downloads/dconnect/` принадлежат пользователю. «Удаление» = скрытие из списка (метаданные). Метода удаления с диска нет и не будет (FR-3b.4/3b.6) |
| **Никакой установки/клиента на ПК** | Это и есть позиционирование продукта |
| **Ни одного сетевого запроса наружу** | Приватность; ПК может быть без интернета — страница работает офлайн |
| **Файлы только в `Downloads/dconnect/`** | Видны в файловом менеджере, переживают удаление приложения |
| **Путь на диске не строится из имени файла** | Имя = `<id>__<sanitized-name>`, только через санитайзер |

## Tech Stack

| Компонент | Решение |
|---|---|
| Язык / UI | Kotlin + Jetpack Compose (Material3), Android-only, без Compose Multiplatform |
| HTTP-сервер | **Ktor Server, движок CIO, ветка 3.x** |
| targetSdk | **36** |
| minSdk | **34** (Android 14) — целевое устройство; Android 10 — отдельная задача после MVP |
| Порт | `17321`, константа в `BuildConfig.SERVER_PORT` |
| mDNS | `NsdManager` (без сторонних библиотек), имя `dconnect-<id>` |
| Хранилище | `MediaStore.Downloads` + `RELATIVE_PATH=Downloads/dconnect/`
| JSON | `org.json` / строки. **Без kotlinx.serialization** |
| Жизненный цикл | Foreground Service `dataSync` + idle-timer 10 мин |

### Запрещённые технологии — не предлагать и не добавлять

- **Javalin / Jetty** — Servlet-контейнер не работает на Android.
- **NanoHTTPD** — не обновляется с 2016.
- **Ktor 2.x** — устаревшая ветка; версия только 3.x, при проблемах менять движок (CIO → Netty), но не версию.
- WebRTC, WebSocket, SSE, PWA, service worker, десктоп-клиент, облако, аккаунты, аналитика.
- Kotlinx.serialization, Room, Hilt/Dagger, любые «на всякий случай» зависимости.

## Сборка и проверка

- Сборка **только** через `./gradlew` (Android Studio не используется для сборки/деплоя).
- `./gradlew :app:assembleDebug` — сборка.
- `./gradlew :app:installDebug` — установка на устройство.
- `./gradlew :app:lintVitalRelease` — **0 errors**, обязательное условие любого PR.
- `./gradlew :app:testDebugUnitTest` — unit-тесты.
- `bash scripts/smoke-test.sh` — end-to-end через `adb forward` + `curl`.
- Compose preview недоступен вне Android Studio — проверять на устройстве/эмуляторе.

## Работа с документацией: context7 — обязательный шаг

**Никогда не пиши код по памяти для API, которые могли измениться.** Для Ktor, Android (MediaStore, NsdManager, Foreground Service, разрешения), Compose, Gradle/AGP — сначала смотри актуальную документацию через **context7**.

### Обязательный порядок

1. **Определи, какой API затрагиваешь** (например: `MediaStore.Downloads`, `embeddedServer(CIO)`, FGS `dataSync`, `NsdManager.registerService`).
2. **Найди актуальную документацию через context7** — и именно для нужной версии (Ktor 3.x, а не «Ktor вообще»).
3. **Прочитай документацию, а не заголовок.** Не начинай писать код, пока не увидел сигнатуры, требования к разрешениям, ограничения и примеры.
4. **Проверь соответствие спеке**: если документация говорит иначе, чем спека, — эскалируй (см. ниже), не выбирай молча.
5. **Пиши код**, ссылаясь в PR на то, что именно проверено по документации.

### Если нашёл ошибку в документации или в спеке

**Запрещено гадать и «поправить по смыслу».** Порядок строгий:

1. **Прочитай полный текст ошибки целиком** — от первой строки до последней, включая `Caused by:`, номера строк, имена файлов и стектрейс. Не читай по диагонали и не выдёргивай одну строку.
2. **Прочитай текст ошибки дословно, прежде чем что-либо менять.** Если ошибка из Gradle/Kotlin/lint — сначала понять, что именно он требует, а не подбирать правки перебором.
3. **Локализуй причину**: какой файл, какая строка, какое API, какая версия.
4. **Если ошибка указывает на несоответствие спеке** — не правь спеку сам. Опиши проблему в issue и задай вопрос.
5. **Исправляй только осознанно** и объясни в PR/коммите, что именно текст ошибки сказал и почему правка такая.
6. **Если после прочтения причины не ясно** — остановись и спроси. Один вопрос дешевле неверной «догадки».

> ❌ Плохо: «не собирается — попробую поменять версию / закомментировать / добавить ещё одну зависимость».
> ✅ Хорошо: «`error: unresolved reference: receiveMultipart` — в Ktor 3.x функция в другом артефакте; прочитал doc, добавляю `ktor-server-core`… (дальше ссылка на источник)».

### Проверка перед изменением зависимостей

- Версии — только актуальные стабильные; **проверить через context7**, что API пишется под эту версию.
- Откат на устаревшую ветку (например Ktor 2.x) — не решение проблемы, а её перенос. Менять подход/движок.
- Новая зависимость = обоснование в PR: что даёт, чем нельзя обойтись, сколько весит (APK ≤ 10 MB).

## Архитектура (зафиксировано в спеке #1)

```
app/src/main/java/com/dconnect/
├── server/     ServerEngine (Ktor CIO), ServerService (FGS), ServerLifecycle,
│               StatusHandler, StaticHandler, HostValidation
├── storage/    FileRepository (Downloads/dconnect/), AppIdManager
├── mdns/       MdnsAdvertiser (NsdManager)
├── network/    NetworkMonitor (ConnectivityManager)
└── ui/         MainActivity, MainScreen, MainViewModel, components/, theme/

app/src/main/assets/index.html      — единственный файл фронтенда, ванильный JS
scripts/smoke-test.sh               — e2e проверка
```

### HTTP API — границы и семантика

- `POST /upload` — multipart, один файл на запрос, потоковая запись, лимит 2 GiB → `413`, нет поля → `400`, мало места → `507`.
- `GET /files` — `incoming[]` + `outgoing[]`, пустые массивы вместо `404`.
- `GET /files/{id}` — бинарный поток, `HEAD` без тела, `404` при id не по `^[a-f0-9]{6,32}$`.
- `DELETE /files/{id}` — **только скрытие из списка**, файл на диске остаётся. Параметра `purge` не существует.
- `GET /status` — для polling вкладки.
- `GET /` и `/assets/*` — статика из APK.
- Все ответы: `Cache-Control: no-store`; ошибки `{"error":"<код>","message":"<текст>"}`.
- **`Host`-валидация** (`*.local`, `localhost`, приватные IP) → иначе `403` (анти-DNS-rebinding).

### Дизайн — единый источник

Палитра, скругления и типографика задаются один раз и дублируются как CSS-переменные в `index.html` и как константы Compose-темы. Текст, цвета и отступы не хардкодить в `@Composable` — только через тему и `strings.xml` (RU + EN).

## Правила работы

- **Никакой реализации без issue.** Спека #1 → задачи #2–#8. Работа только по issue, без «заодно поправил».
- **Один issue = одна ветка = один PR** (squash-merge). Ветка: `feature/<номер>-<кратко>`, `fix/...`, `chore/...`.
- **Никогда не писать напрямую в `main`.**
- **Никаких сюрпризов.** Нужен новый файл, API, зависимость или изменение контракта — поднять вопрос, а не добавлять «за борт».
- Коммиты: одна тема = один коммит, `feat(server): …`, `fix(storage): …`, `chore(deps): …`.
- Не менять спеку молча: спорное решение → комментарий в issue #1.
- Открытые вопросы спеки (TLS, ZIP, состав списка, PIN) имеют дефолты — **не решать их самостоятельно в коде**.

## Git Safety

⚠️ Деструктивные git-команды — только после описания на русском, что произойдёт, и проверки `git status` / `git diff`.

| Запрещено без проверки | Альтернатива |
|---|---|
| `git reset --hard` | `git reset --soft` / `--mixed` |
| `git clean -fdx` | `git clean -fd` |
| `git push --force` | `git push --force-with-lease` |
| `git rm -r --cached .` | `git rm --cached <path>` точечно |
| `git checkout --orphan` | предупредить и показать diff |

## Definition of Done для любой задачи

- [ ] Соблюдены инварианты из «Что нельзя нарушать никогда».
- [ ] Документация по затронутым API проверена через context7 (указать в PR, что именно проверено).
- [ ] Ошибки сборки/линта прочитаны полностью, причина понята, исправление объяснено — без перебора вариантов.
- [ ] `./gradlew :app:assembleDebug` и `:app:lintVitalRelease` — 0 errors; unit-тесты зелёные.
- [ ] Проверено на устройстве или эмуляторе (для серверных и UI-задач), для API-задач — smoke-скрипт.
- [ ] Соблюдены NFR: потоковость (heap не растёт на файлах ≥ 1 GB), APK ≤ 10 MB, RU + EN строки.
- [ ] Спека #1 и `about-app.md` не противоречат сделанному; если противоречат — вопрос задан, а не «решён» в коде.

## Локальный тулчейн (проверенные факты, не оценка)

Зафиксировано владельцем проекта — воспроизводится на его машине:

| Компонент | Версия |
|---|---|
| Gradle | **9.8.0** (build 2026-09-24) |
| Kotlin (в Gradle) | 2.4.10 |
| Launcher / Daemon JVM | **JDK 25** (Adoptium 25.0.4.1+1-LTS) |
| OS | Windows 11 amd64 |

Из этого следует:

- `9.8.0` — существующая и рабочая версия; wrapper может ссылаться на неё (`distributionUrl=…gradle-9.8.0-bin.zip`).
- **JDK 25 — целевая JVM сборки.** Если библиотека не поддерживает JVM 25 (частый случай у AGP/Ktor), не понижать JDK самовольно: сначала проверить по context7 требование и записать причину. Если нужен другой JDK — это решение владельца, спросить.
- Kotlin в Gradle (2.4.10) — это версия, которой запускаются build-скрипты. Версия Kotlin **компилятора проекта** задаётся плагином в `libs.versions.toml` и может быть выше/ниже.

## Проверка версий руками (у владельца есть всё, у агента — нет)

Агент работает в среде без JDK и без доступа к Maven-реестрам. Поэтому **агент не определяет версии, а читает их из документации (context7) и проверяет резолв на машине владельца командами**:

```bash
./gradlew --version
./gradlew buildEnvironment
./gradlew :app:dependencies --configuration debugRuntimeClasspath
```

Доказательство, которое засчитывается как факт: вывод этих команд в PR. «Я проверил в документации» — не равно «резолвится»; нужны обе вещи.

## Language policy

Agents do not have sufficient command of Russian to produce user-facing text. Therefore:

| What | Language | Where |
|---|---|---|
| Code, identifiers, comments | English | everywhere |
| API fields, error codes, paths | English, `snake_case` | server responses |
| Logs (`Log.d`, etc.) | English | logcat |
| Commit messages, branch names | English | git |
| User-facing text (app UI, browser page) | **RU + EN, both mandatory** | `res/values/strings.xml` (EN), `res/values-ru/strings.xml` (RU), dictionary inside `index.html` |

Rules:

1. **The server never produces human-readable text.** API errors are `{"error":"<snake_case>"}` plus data fields only — no `message`, no `detail`, no exception text, no stack traces.
2. **Agents do not invent Russian strings.** Russian copy comes verbatim from the spec / `about-app.md`, or is marked `TODO(ru)` and raised as a question. Translating "from memory" is forbidden.
3. **English is the source**, Russian is a translation of the same key. `strings.xml` keys are always English (`upload_button`, `error_file_too_large`).
4. **No string concatenation on the server** (`"File " + name + " too big"`). Send the code; the client assembles the sentence.
5. **Client must have a fallback** for unknown codes — a generic message, never blank UI or `undefined`.
