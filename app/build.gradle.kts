plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.kb.redpacket"
    compileSdk = 34

    defaultConfig {
        minSdk = 23
        targetSdk = 34
    }

    flavorDimensions += "tier"
    productFlavors {
        create("modern") {
            dimension = "tier"
            applicationId = "com.kb.redpacket"
            versionCode = 9
            versionName = "2.2.5"
        }
        create("legacy") {
            dimension = "tier"
            applicationId = "com.kb.redpacket.legacy"
            minSdk = 23
            targetSdk = 27
            versionCode = 109
            versionName = "2.2.5-legacy"
        }
        create("sound") {
            dimension = "tier"
            applicationId = "com.kb.redpacket.sound"
            minSdk = 23
            targetSdk = 27
            versionCode = 209
            versionName = "2.2.5-sound"
        }
    }

    buildFeatures {
        buildConfig = true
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
    // 仅官方 androidx 基础库（NotificationCompat 等）
    implementation("androidx.core:core-ktx:1.12.0")
}
