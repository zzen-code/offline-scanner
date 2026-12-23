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
        versionCode = 4
        versionName = "0.3.0-stage3"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // 阶段二引入 OpenCV，阶段三引入 ONNX Runtime；AAR 内其他 ABI 的 .so 不进入 APK。
        // 最终只保留 arm64-v8a，避免 APK 被 x86/armeabi-v7a 原生库膨胀。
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
        // 原生库不压缩存储，便于 Android 15 的 16 KB page-size 加载器直接映射；
        // 构建后再用 zipalign -c -P 16 4 复核实际对齐。
        jniLibs {
            useLegacyPackaging = false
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
    // OCR 与 AI 找边共用 ONNX Runtime；1.22.0 的 arm64 JNI 库为 16 KB ELF 对齐。
    implementation(libs.onnxruntime.android)
    // PDFBox-Android：Type0/CID 字体子集 + PDF 3 Tr 不可见文字层；包含 BouncyCastle 传递依赖。
    implementation(libs.pdfbox.android)

    testImplementation(libs.junit)
}
