plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.xenonlink360.app"
    compileSdk = 31
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.xenonlink360.app"
        minSdk = 21
        targetSdk = 31

        versionCode = 1
        versionName = "1.0.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}
