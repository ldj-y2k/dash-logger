import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// The signing key and its password are private, so they are not in the repository.
val signing = Properties().apply { rootProject.file("signing.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }

android {
    namespace = "com.dashlogger.app"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.dashlogger.app"
        minSdk = 26
        targetSdk = 34
        versionCode = 14
        versionName = "0.6.2"
    }
    signingConfigs {
        // Same key as the ready-made APK, so new builds install over it and keep your data.
        if (signing.containsKey("password")) getByName("debug") {
            storeFile = rootProject.file("dash-logger.keystore")
            storePassword = signing.getProperty("password"); keyAlias = "dash"; keyPassword = signing.getProperty("password")
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
