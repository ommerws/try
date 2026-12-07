plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.weinproduction.isle"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.weinproduction.isle"
        minSdk = 26
        targetSdk = 34
        versionCode = 6
        versionName = "1.5"
    }
    // one fixed key for every build, so a new APK installs over the old one
    signingConfigs {
        create("isle") {
            storeFile = file("isle.jks")
            storePassword = "merchants-isle"
            keyAlias = "isle"
            keyPassword = "merchants-isle"
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("isle")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("org.nanohttpd:nanohttpd:2.3.1")
    implementation("com.google.zxing:core:3.5.3")
}
