plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Version number goes up automatically with each GitHub build
val buildNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "com.mahfuz.englishcompanion"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.mahfuz.englishcompanion"
        minSdk = 26
        targetSdk = 35
        versionCode = buildNumber
        versionName = "0.4.$buildNumber"
        ndk {
            // Real phones use ARM chips. x86_64 is added only for the automatic virtual-phone test build
            // (gradle ... -PphoneTest), so the APK you download stays small.
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
            if (project.hasProperty("phoneTest")) abiFilters += "x86_64"
        }
    }

    signingConfigs {
        // A fixed key, so every new APK installs over the old one (settings are kept)
        create("companion") {
            storeFile = rootProject.file("keystore/companion.jks")
            storePassword = "companion123"
            keyAlias = "companion"
            keyPassword = "companion123"
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("companion")
        }
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("companion")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging {
        // compress the voice-detector engine inside the APK (smaller download)
        jniLibs { useLegacyPackaging = true }
    }
    buildFeatures {
        compose = true
    }
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.13.1")
    // On-device neural voice detector (Silero VAD model in assets/)
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
}
