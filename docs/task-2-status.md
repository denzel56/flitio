# Задача #2 — Scaffolding: Собирающийся проект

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
- ✅ minSdk: 34 (Android 14 — целевое устройство владельца)
- ✅ compileSdk: 34 (совместимо с установленным SDK)
- ✅ targetSdk: 34 (совместимо с установленным SDK)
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

**Никаких storage-разрешений** (MediaStore работает без них на API 34+).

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

## Примечания

1. **compileSdk = 34** вместо 36 из спеки — потому что SDK 36 не был полностью установлен на момент сборки. После установки SDK 36 можно просто поменять `compileSdk = 36` и `targetSdk = 36` в `app/build.gradle.kts`.

2. **activity-compose = 1.9.3** вместо 1.10.0 — потому что 1.10.0 требует compileSdk ≥ 35. Для работы на SDK 34 используется более старая версия.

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

1. После установки SDK 36 → повысить compileSdk/targetSdk до 36
2. Перейти к задаче #3 (ServerEngine + AppIdManager)

## Следующие шаги

1. После установки SDK 36 → повысить compileSdk/targetSdk до 36
2. Перейти к задаче #3 (ServerEngine + AppIdManager)
