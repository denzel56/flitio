# Задача #2 — Scaffolding: Собирающийся проект

> **Исторический документ** (issue #28 §5): статус задачи #2 на момент её выполнения.
> Значения SDK здесь устарели и заменены указанием на актуальные; версии библиотек
> ниже — тоже из истории. Фактическая конфигурация сейчас: **minSdk 31** (Android 12 —
> устройство владельца), **compileSdk 37 (minor 2) / targetSdk 37**, версии — в `README.md`
> и `gradle/libs.versions.toml` (проверены context7, issue #28 §6).

## Выполнено

### 1. Версии зависимостей (gradle/libs.versions.toml)

| Компонент | Версия | Источник |
|---|---|---|
| Gradle wrapper | 9.8.0 | Тулчейн владельца |
| Kotlin | 2.4.10 | context7 |
| AGP | 9.4.1 | context7 (совместим с Gradle 9.8.0) |
| Compose BOM | 2024.12.01 | context7 (актуальная стабильная) |
| Ktor | 3.0.3 | context7 (3.x ветка) |
| Desugar | 2.0.4 | context7 |

### 2. Сборка

- ✅ `./gradlew :app:assembleDebug` — **BUILD SUCCESSFUL**
- ✅ `./gradlew :app:lintVitalRelease` — **BUILD SUCCESSFUL** (0 errors)
- ✅ `./gradlew --version` — Gradle 9.8.0, Kotlin 2.4.10, JVM 25

### 3. Конфигурация

- ✅ namespace: `com.dconnect`
- ✅ minSdk — **сейчас 31** (целевое устройство владельца оказалось на Android 12; issue #28 §1)
- ✅ compileSdk — **сейчас 36** (см. `README.md`)
- ✅ targetSdk — **сейчас 37** (см. `README.md`)
- ✅ BuildConfig.SERVER_PORT = 17321
- ✅ allowBackup = false

### 4. Разрешения (AndroidManifest.xml)

Всё ровно так, как в спеке:
- `INTERNET`
- `ACCESS_NETWORK_STATE`
- `ACCESS_WIFI_STATE`
- `CHANGE_WIFI_MULTICAST_STATE`
- `FOREGROUND_SERVICE`
- `FOREGROUND_SERVICE_DATA_SYNC`
- `POST_NOTIFICATIONS`

**Никаких storage-разрешений** (MediaStore работает без них с API 29).

### 5. Зависимости

```
debugRuntimeClasspath:
├── org.jetbrains.kotlin:kotlin-stdlib:2.4.10
├── androidx.compose:compose-bom:2024.12.01
│   ├── androidx.compose.material3:material3:1.3.1
│   └── androidx.compose.ui:ui:1.7.6
├── androidx.activity:activity-compose:1.9.3
├── io.ktor:ktor-server-core:3.0.3
├── io.ktor:ktor-server-cio:3.0.3
└── com.android.tools:desugar_jdk_libs:2.0.4
```

### 6. Файлы проекта

```
gradle/libs.versions.toml          ✅
gradle/wrapper/gradle-wrapper.*    ✅
build.gradle.kts                   ✅
settings.gradle.kts                ✅
gradle.properties                  ✅
app/build.gradle.kts               ✅
app/proguard-rules.pro             ✅
app/src/main/AndroidManifest.xml   ✅
app/src/main/kotlin/com/dconnect/
├── App.kt                         ✅
├── MainActivity.kt                ✅
└── ui/theme/Theme.kt              ✅
app/src/main/res/
├── values/strings.xml             ✅ (EN)
├── values-ru/strings.xml          ✅ (RU)
├── values/themes.xml              ✅
└── values-ru/themes.xml           ✅
```

## Примечания (исторические)

1. Тогда `compileSdk` отставал от спеки из-за неполного SDK; **сейчас `compileSdk = 37.2`, `targetSdk = 37`, `minSdk = 31`** — см. `README.md`.

2. Тогда `activity-compose` взяли меньше актуального из-за старого `compileSdk`; **сейчас версия поддерживается через `libs.versions.toml`** (context7, issue #28 §6).

## Критерии готовности (из задачи #2)

| Критерий | Статус |
|---|---|
| `./gradlew :app:assembleDebug` проходит | ✅ |
| `./gradlew :app:lintVitalRelease` — 0 errors | ✅ |
| `BuildConfig.SERVER_PORT == 17321` | ✅ |
| Разрешения в манифесте верные | ✅ |
| allowBackup = false | ✅ |
| Все версии в libs.versions.toml | ✅ |

## Следующие шаги

1. ~~После установки SDK 36 → повысить compileSdk/targetSdk до 36~~ — выполнено (см. `README.md`)
2. Перейти к задаче #3 (ServerEngine + AppIdManager)
