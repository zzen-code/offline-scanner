package com.offlinescanner.app.inference

import ai.onnxruntime.OrtEnvironment
import com.offlinescanner.app.debug.DiagnosticsLog

data class OnnxRuntimeStatus(
    val success: Boolean,
    val version: String,
    val durationMs: Long,
    val error: String? = null,
)

/**
 * 全应用共用的 ONNX Runtime 环境。
 *
 * 只初始化一次原生库；OCR 与 AI 找边各自创建独立 [ai.onnxruntime.OrtSession]，
 * 但共用同一个进程级 [OrtEnvironment]，避免重复加载 ONNX Runtime 原生库。
 */
object OnnxRuntimeRuntime {

    @Volatile
    private var status: OnnxRuntimeStatus? = null

    fun initialize(diagnostics: DiagnosticsLog): OnnxRuntimeStatus {
        status?.let { return it }
        synchronized(this) {
            status?.let { return it }
            val startNs = System.nanoTime()
            val result = try {
                val environment = OrtEnvironment.getEnvironment()
                val version = environment.version ?: "未知版本"
                OnnxRuntimeStatus(
                    success = true,
                    version = version,
                    durationMs = (System.nanoTime() - startNs) / 1_000_000L,
                )
            } catch (t: Throwable) {
                OnnxRuntimeStatus(
                    success = false,
                    version = "未知版本",
                    durationMs = (System.nanoTime() - startNs) / 1_000_000L,
                    error = t.message ?: t.javaClass.simpleName,
                )
            }
            status = result
            if (result.success) {
                diagnostics.info(
                    "ONNX",
                    "ONNX Runtime 初始化成功：v${result.version}，耗时 ${result.durationMs} ms",
                )
            } else {
                diagnostics.error(
                    "ONNX",
                    "ONNX Runtime 初始化失败：${result.error}，耗时 ${result.durationMs} ms",
                )
            }
            return result
        }
    }

    fun current(): OnnxRuntimeStatus? = status

    /** 未成功初始化时抛出可读错误，让 OCR/找边走显式失败而不是静默降级成假结果。 */
    fun requireReady(): OnnxRuntimeStatus {
        val current = status
            ?: throw IllegalStateException("ONNX Runtime 尚未初始化")
        if (!current.success) {
            throw IllegalStateException("ONNX Runtime 初始化失败：${current.error ?: "未知错误"}")
        }
        return current
    }

    fun environment(): OrtEnvironment {
        requireReady()
        return OrtEnvironment.getEnvironment()
    }
}
