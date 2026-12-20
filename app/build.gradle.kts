plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.sdprojectgh.distbuilder"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.sdprojectgh.distbuilder"
        minSdk = 26
        // Target SDK 28 on purpose: apps targeting 29+ may not execute binaries from their own
        // storage, and npm packages such as esbuild ship native executables that must run.
        targetSdk = 28
        versionCode = System.getenv("VERSION_CODE")?.toIntOrNull() ?: 1
        versionName = System.getenv("VERSION_NAME") ?: "1.0.0"

        ndk {
            // nodejs-mobile ships Node.js for 64-bit ARM phones, which is what almost every phone is.
            abiFilters += "arm64-v8a"
        }
    }

    packaging {
        jniLibs {
            // Extract the libraries on install so libnodew.so can be executed from disk.
            useLegacyPackaging = true
        }
    }

    lint {
        // Lint flags the old target SDK as an error for Google Play; this app is installed directly.
        checkReleaseBuilds = false
        abortOnError = false
    }

    signingConfigs {
        create("release") {
            // Stable key so every release can be installed as an update of the previous one.
            storeFile = rootProject.file("signing/release.jks")
            storePassword = "distbuilder"
            keyAlias = "distbuilder"
            keyPassword = "distbuilder"
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        viewBinding = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.documentfile:documentfile:1.0.1")
}
