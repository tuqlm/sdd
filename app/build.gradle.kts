plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.fastscreentranslator"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.example.fastscreentranslator"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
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
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("com.google.android.material:material:1.11.0")

    // ML Kit OCR Tiếng Trung Offline
    implementation("com.google.mlkit:text-recognition-chinese:16.0.0")
    // ML Kit Dịch Trung -> Việt Offline
    implementation("com.google.mlkit:translate:17.0.2")
    // Coroutines tốc độ cao
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")
}
