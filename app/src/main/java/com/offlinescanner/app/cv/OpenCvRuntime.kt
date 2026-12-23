package com.offlinescanner.app.cv

import com.offlinescanner.app.debug.DiagnosticsLog
import org.opencv.android.OpenCVLoader

data class OpenCvInitResult(
    val success: Boolean,
    val version: String,
    val durationMs: Long,
    val error: String?,
)

/**
 * OpenCV 4.12.0 官方 Maven AAR 的进程级初始化。
 *
 * 必须使用 OpenCVLoader.initLocal()：它直接加载 APK 内打包的 libopencv_java4.so，
 * 不依赖 OpenCV Manager，也不涉及任何联网下载。
 */
object OpenCvRuntime {

    @Volatile
    var result: OpenCvInitResult? = null
        private set

    @Synchronized
    fun initialize(diagnostics: DiagnosticsLog): OpenCvInitResult {
        result?.let { return it }

        val startNs = System.nanoTime()
        var failure: Throwable? = null
        val success = try {
            OpenCVLoader.initLocal()
        } catch (t: Throwable) {
            failure = t
            false
        }
        val durationMs = (System.nanoTime() - startNs) / 1_000_000L
        val version = OpenCVLoader.OPENCV_VERSION
        val initResult = OpenCvInitResult(
            success = success,
            version = version,
            durationMs = durationMs,
            error = failure?.let { "${it.javaClass.simpleName}: ${it.message ?: "无消息"}" },
        )
        result = initResult

        if (success) {
            diagnostics.info("OpenCV", "OpenCVLoader.initLocal() 成功：版本 v$version，耗时 $durationMs ms")
        } else {
            diagnostics.error(
                "OpenCV",
                "OpenCVLoader.initLocal() 失败：目标版本 v$version，耗时 $durationMs ms，原因 ${initResult.error ?: "返回 false"}",
                failure,
            )
        }
        return initResult
    }

    fun isReady(): Boolean = result?.success == true

    fun requireReady() {
        val current = result
        check(current != null && current.success) {
            "OpenCV 初始化失败：${current?.error ?: "尚未初始化"}"
        }
    }
}
