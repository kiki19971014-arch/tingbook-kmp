plugins {
    id("com.android.application")
    kotlin("android")
}

android {
    namespace = "com.tingbook.kmp"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.tingbook.kmp"
        minSdk = 24
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation(project(":shared"))
}
