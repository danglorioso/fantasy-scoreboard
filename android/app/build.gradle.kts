plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.danglorioso.fantasyscoreboard"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.danglorioso.fantasyscoreboard"
        minSdk = 24          // Android TV 7 (Nougat) and later
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }

    // A fixed key for sideloading, so a new build installs over the old one.
    // (Not a Play Store key: this app is only installed by hand.)
    signingConfigs {
        create("sideload") {
            storeFile = file("sideload.keystore")
            storePassword = "fantasy-sideload"
            keyAlias = "sideload"
            keyPassword = "fantasy-sideload"
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("sideload")
        }
        getByName("debug") {
            signingConfig = signingConfigs.getByName("sideload")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    lint { abortOnError = false }
}
