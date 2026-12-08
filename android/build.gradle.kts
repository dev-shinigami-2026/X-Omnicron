plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "xo.android"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.xomnicron.app"
        minSdk = 26
        targetSdk = 36
        versionName = Regex("APP_VERSION = \"([^\"]+)\"").find(rootProject.file("core/src/main/kotlin/xo/core/Model.kt").readText())!!.groupValues[1]
        // 1.2.3 -> 10203, so every release installs over the one before it.
        versionCode = versionName!!.split(".").map(String::toInt).let { (a, b, c) -> a * 10000 + b * 100 + c }
    }

    // Release signing comes only from the environment (GitHub Actions secrets or your own shell):
    // XO_ANDROID_KEYSTORE (path to the .jks), XO_ANDROID_KEYSTORE_PASSWORD, XO_ANDROID_KEY_ALIAS,
    // XO_ANDROID_KEY_PASSWORD. Without them the release APK is built unsigned and must not be published.
    val keystore = System.getenv("XO_ANDROID_KEYSTORE")?.let(::file)?.takeIf { it.isFile }
    signingConfigs {
        if (keystore != null) {
            create("release") {
                storeFile = keystore
                storePassword = System.getenv("XO_ANDROID_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("XO_ANDROID_KEY_ALIAS")
                keyPassword = System.getenv("XO_ANDROID_KEY_PASSWORD")
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            // No code shrinking: the app relies on reflection-free kotlinx.serialization, but keeping
            // the release identical to the tested debug code is safer than an untested R8 build.
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(project(":core"))
    implementation(platform("androidx.compose:compose-bom:2026.06.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
}
