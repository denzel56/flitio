import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Без keystore.properties release падает, debug собирается.
val keystorePropsFile = rootProject.file("keystore.properties")
val releaseSigning: Properties? =
    if (keystorePropsFile.exists()) {
        Properties().apply { keystorePropsFile.inputStream().use { load(it) } }.also { props ->
            val missing = listOf("storeFile", "storePassword", "keyAlias", "keyPassword")
                .filter { props.getProperty(it).isNullOrBlank() }
            if (missing.isNotEmpty()) {
                error(
                    "Release signing: keystore.properties is missing $missing. " +
                        "See README → «Сборка для релиза».",
                )
            }
        }
    } else {
        null
    }

android {
    namespace = "com.flitio"
    // compileSdk 37 (minor 2) — SDK установлен владельцем (PR #29): compose 1.13.x
    // требует compileSdk 37.1+ (checkDebugAarMetadata), базового 37.0 мало.
    // compileSdk ≥ targetSdk осознанно (owner, PR #29): API 37 доступен для
    // компиляции, поведение целевое — targetSdk 37, minSdk 31 (Android 12).
    compileSdk {
        version =
            release(37) {
                minorApiLevel = 2
            }
    }

    sourceSets["main"].kotlin.srcDir("src/main/kotlin")

    signingConfigs {
        if (releaseSigning != null) {
            create("release") {
                storeFile = rootProject.file(releaseSigning.getProperty("storeFile"))
                storePassword = releaseSigning.getProperty("storePassword")
                keyAlias = releaseSigning.getProperty("keyAlias")
                keyPassword = releaseSigning.getProperty("keyPassword")
            }
        }
    }

    defaultConfig {
        applicationId = "com.flitio"
        // Target device of the owner is Android 12 (API 31, spec #1 / issue #28 §1):
        // with a higher minSdk the app would not install there at all.
        minSdk = 31
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"
        // Аварийный fallback (issue #49): фактический порт — случайный из
        // 20000..40000, сохраняется в SharedPreferences (AppIdManager.serverPort).
        // Константа остаётся только для: (1) последней попытки bind, если весь
        // диапазон занят, (2) дефолта installRequestGuard в contract-тестах.
        buildConfigField("int", "SERVER_PORT", "17321")
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildTypes {
        release {
            if (releaseSigning != null) {
                signingConfig = signingConfigs.getByName("release")
            } else {
                // Only the tasks that actually produce a signed artifact need the
                // keystore. Everything else on the release variant (lintVitalRelease,
                // preReleaseBuild, compileRelease…) must run without it: CI has no
                // keystore.properties (gitignored), so a broader filter made every
                // CI run red and the DoD gate unrunnable (issue #89).
                val signingTasks = setOf("assembleRelease", "packageRelease", "bundleRelease")
                tasks.matching { it.name in signingTasks }.configureEach {
                    doFirst {
                        error(
                            "Release signing not configured: create keystore.properties in the repo root " +
                                "(see README → «Сборка для релиза»): " +
                                "storeFile, storePassword, keyAlias, keyPassword.",
                        )
                    }
                }
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }
}

dependencies {
    val composeBom = platform(libs.compose.bom)
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    // Icons of the screen redesign (issue #58) — version comes from the BOM.
    implementation(libs.compose.material.icons)
    implementation(libs.activity.compose)
    // viewModel() + ViewModel in Compose (issue #16: «Состояние — ViewModel +
    // StateFlow, переживает поворот экрана»). Not in the Compose BOM.
    implementation(libs.lifecycle.viewmodel.compose)

    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.cio)

    testImplementation(libs.junit)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.robolectric)
    // issue #60: the screen's «Запустить»/«Повторить» must request the FGS
    // session — asserted by tapping the real button (version from the BOM).
    testImplementation(libs.compose.ui.test.junit4)
    // Declares the ComposeRule host activity in the debug manifest Robolectric
    // reads — without it the rule fails with "Unable to resolve activity".
    debugImplementation(libs.compose.ui.test.manifest)
    // test-only: in-process Ktor engine for POST /upload contract tests
    // (same release train as the server artifacts — no new version introduced)
    testImplementation(libs.ktor.server.test.host)

    coreLibraryDesugaring(libs.desugar.jdk.libs)
}
