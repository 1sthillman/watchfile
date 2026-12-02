plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.asel.watchmic"
    compileSdk = 34

    defaultConfig {
        applicationId = "app.asel.watchmic"
        minSdk = 31
        targetSdk = 34
        versionCode = 2
        versionName = "0.2-vosk"
        
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    buildTypes {
        release { 
            isMinifyEnabled = false
            // Vosk model dosyalarını sıkıştırma
            packagingOptions {
                jniLibs {
                    useLegacyPackaging = true
                }
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    
    packagingOptions {
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

dependencies {
    // Vosk - Offline Speech Recognition
    implementation("com.alphacephei:vosk-android:0.3.47")
    
    // JSON parsing
    implementation("org.json:json:20230227")
}
