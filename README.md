# dconnect — Android Project Scaffolding

## Структура проекта

Создан базовый каркас проекта для задачи #2 (Scaffolding).

## Установка зависимостей

Для завершения настройки необходимо:

1. Установить Android SDK Platform 36 (или выше) через SDK Manager
2. Выполнить `./gradlew :app:assembleDebug` для сборки

## Версии зависимостей

- Gradle: 9.8.0
- Kotlin: 2.4.10
- AGP: 9.4.1
- Compose BOM: 2024.12.01
- Ktor: 3.0.3
- minSdk: 34
- targetSdk: 34 (можно повысить до 36 после установки SDK)
- compileSdk: 34 (можно повысить до 36 после установки SDK)

## Готовые файлы

- `gradle/libs.versions.toml` — версии зависимостей
- `build.gradle.kts` — корневой файл сборки
- `settings.gradle.kts` — настройки репозиториев
- `gradle/wrapper/gradle-wrapper.properties` — Gradle wrapper
- `app/build.gradle.kts` — конфигурация приложения
- `app/src/main/AndroidManifest.xml` — манифест
- `app/src/main/kotlin/com/dconnect/MainActivity.kt` — основной класс
- `app/src/main/kotlin/com/dconnect/App.kt` — Application
- `app/src/main/kotlin/com/dconnect/ui/theme/Theme.kt` — тема
- `app/src/main/res/values/strings.xml` — строки (EN)
- `app/src/main/res/values-ru/strings.xml` — строки (RU)
- `app/src/main/res/values/themes.xml` — темы
- `app/proguard-rules.pro` — ProGuard правила

## Далее

После установки SDK можно приступать к задаче #3 (ServerEngine + AppIdManager).
