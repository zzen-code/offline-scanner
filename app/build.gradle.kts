plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.offlinescanner.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.offlinescanner.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 3
        versionName = "0.2.1-stage2.5"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // 阶段二引入 OpenCV，NDK 只保留 arm64-v8a；AAR 内其他 ABI 的 .so 不进入 APK。
        // 阶段一 APK 中仅有 AndroidX/CameraX 自带的三个 arm64 原生库，阶段二额外增加 OpenCV 库。
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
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
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)

    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)

    implementation(libs.androidx.exifinterface)
    implementation(libs.kotlinx.serialization.json)
    // 官方 Maven Central 坐标；AAR 自带 Java API 与 arm64-v8a/其他 ABI 原生库。
    implementation(libs.opencv)

    testImplementation(libs.junit)
}
