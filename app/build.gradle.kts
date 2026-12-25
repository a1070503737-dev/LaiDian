plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.callerfloat"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.callerfloat"
        minSdk = 29
        targetSdk = 35
        versionCode = 22
        versionName = "2.0.2"
    }

    signingConfigs {
        getByName("debug") {
            val userDebugKeystore = file("${System.getProperty("user.home")}/.android/debug.keystore")
            if (userDebugKeystore.isFile) {
                storeFile = userDebugKeystore
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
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
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
