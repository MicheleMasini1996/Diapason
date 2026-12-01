plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "it.michele.diapason"
    compileSdk = 37
    ndkVersion = "29.0.14206865"

    defaultConfig {
        applicationId = "it.michele.diapason"
        minSdk = 26
        targetSdk = 36
        versionCode = 15
        versionName = "2.4"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            // `-Pabi=arm64-v8a` builds the native engine for one phone type only: much faster
            // and lighter during development. Without it, all supported phones are covered.
            val onlyAbi = providers.gradleProperty("abi").orNull
            // -Pabi=arm64-v8a (or a comma list) builds only those phone types. By default: every
            // Android phone (64- and 32-bit ARM); x86_64 is only for emulators and Chromebooks.
            abiFilters += onlyAbi?.split(",")?.map { it.trim() } ?: listOf("arm64-v8a", "armeabi-v7a")
        }
        externalNativeBuild {
            cmake {
                cppFlags += listOf("-std=c++17")
                arguments += listOf("-DANDROID_STL=c++_shared")
            }
        }
    }

    // The key every copy of the app is signed with. Updates install over a friend's copy only if
    // signed with the same key, so it is kept outside the repo, with a backup (see README).
    val diapasonKey = File(System.getProperty("user.home"), "Documents/App/Diapason-chiave-firma/diapason.keystore")
    signingConfigs {
        create("diapason") {
            storeFile = diapasonKey
            // The standard Android debug-key passwords: this key was created as a debug key.
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            // The same key as the release, so either installs over the other and keeps the library.
            if (diapasonKey.exists()) signingConfig = signingConfigs.getByName("diapason")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName(if (diapasonKey.exists()) "diapason" else "debug")
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests.all {
            it.maxHeapSize = "1g"
            // The check on real recordings needs audio files: see TuningFilesTest.
            it.environment("DIAPASON_TUNING_TEST_DIR", providers.gradleProperty("tuningTestDir").orElse("").get())
            // The check of the tuner on real microphone recordings: see MicFilesTest.
            it.environment("DIAPASON_MIC_TEST_DIR", providers.gradleProperty("micTestDir").orElse("").get())
        }
    }

    packaging {
        jniLibs {
            // The FFmpeg decoder and our engine both ship libc++_shared.so.
            pickFirsts += "**/libc++_shared.so"
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.icons.extended)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.media3.ffmpeg.decoder)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.onnxruntime.android)
    implementation(project(":separation"))

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
}
