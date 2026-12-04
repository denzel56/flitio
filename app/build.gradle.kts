plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.dconnect"
    // compileSdk 37 (minor 2) — SDK установлен владельцем (PR #29): compose 1.13.x
    // требует compileSdk 37.1+ (checkDebugAarMetadata), базового 37.0 мало.
    // targetSdk остаётся 36 (спека #1), minSdk — 31.
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    sourceSets["main"].kotlin.srcDir("src/main/kotlin")

    defaultConfig {
        applicationId = "com.dconnect"
        // Target device of the owner is Android 12 (API 31, spec #1 / issue #28 §1):
        // with a higher minSdk the app would not install there at all.
        minSdk = 31
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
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
    implementation(libs.activity.compose)

    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.cio)

    testImplementation(libs.junit)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.robolectric)
    // test-only: in-process Ktor engine for POST /upload contract tests
    // (same 3.0.3 train as the server artifacts — no new version introduced)
    testImplementation(libs.ktor.server.test.host)

    coreLibraryDesugaring(libs.desugar.jdk.libs)
}
