// 版本矩阵（均为相互兼容的稳定版本）：
//   JDK 17 + Gradle 8.9 + AGP 8.7.3 + Kotlin 2.0.21
//   compileSdk 35 / targetSdk 35 / minSdk 26
//   Compose BOM 2024.12.01 + CameraX 1.4.1
// 如国内网络访问 Maven 较慢，可在 gradle.properties 中把 useAliyunMirror 改为 true。
pluginManagement {
    val useAliyunMirror = providers.gradleProperty("useAliyunMirror")
        .orNull?.toBooleanStrictOrNull() ?: false
    repositories {
        if (useAliyunMirror) {
            maven { url = uri("https://maven.aliyun.com/repository/gradle-plugin") }
            maven { url = uri("https://maven.aliyun.com/repository/google") }
            maven { url = uri("https://maven.aliyun.com/repository/public") }
        }
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        val useAliyunMirror = providers.gradleProperty("useAliyunMirror")
            .orNull?.toBooleanStrictOrNull() ?: false
        if (useAliyunMirror) {
            maven { url = uri("https://maven.aliyun.com/repository/google") }
            maven { url = uri("https://maven.aliyun.com/repository/public") }
        }
        google()
        mavenCentral()
    }
}

rootProject.name = "OfflineScanner"
include(":app")
