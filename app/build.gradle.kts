import java.util.Base64

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.maya.optical"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.maya.optical"
        minSdk = 26
        targetSdk = 35
        versionCode = 37
        versionName = "3.7.0-AUDIO-AND-WAKE-REALFIX"
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    signingConfigs {
        val ksBase64 = System.getenv("MAYA_KEYSTORE_BASE64")
        val ksPass = System.getenv("MAYA_KEYSTORE_PASS")
        val keyAlias = System.getenv("MAYA_KEY_ALIAS")
        val keyPass = System.getenv("MAYA_KEY_PASS")
        if (!ksBase64.isNullOrBlank() && !ksPass.isNullOrBlank() && !keyAlias.isNullOrBlank() && !keyPass.isNullOrBlank()) {
            val ksFile = layout.buildDirectory.file("signing/maya-release.jks").get().asFile
            ksFile.parentFile.mkdirs()
            ksFile.writeBytes(Base64.getDecoder().decode(ksBase64.trim()))
            create("mayaRelease") {
                storeFile = ksFile
                storePassword = ksPass
                this.keyAlias = keyAlias
                keyPassword = keyPass
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("mayaRelease") ?: signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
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
    buildFeatures {
        buildConfig = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.webkit:webkit:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
