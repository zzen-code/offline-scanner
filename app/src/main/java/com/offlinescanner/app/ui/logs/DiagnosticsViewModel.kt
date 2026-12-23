package com.offlinescanner.app.ui.logs

import android.app.Application
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.offlinescanner.app.BuildConfig
import com.offlinescanner.app.OfflineScannerApp
import com.offlinescanner.app.cv.OpenCvRuntime
import com.offlinescanner.app.inference.OnnxRuntimeRuntime

data class DiagnosticEnvironment(
    val appVersion: String,
    val androidVersion: String,
    val device: String,
    val abi: String,
    val openCvStatus: String,
    val openCvReady: Boolean,
    val onnxRuntimeStatus: String,
    val onnxRuntimeReady: Boolean,
    val crashHandlerEnabled: Boolean,
) {
    fun asHeader(): String = buildString {
        appendLine("应用版本：$appVersion")
        appendLine("系统版本：$androidVersion")
        appendLine("设备型号：$device")
        appendLine("支持 ABI：$abi")
        appendLine("OpenCV 初始化状态：$openCvStatus")
        appendLine("ONNX Runtime 初始化状态：$onnxRuntimeStatus")
        appendLine("全局异常捕获：${if (crashHandlerEnabled) "已启用" else "未启用"}")
        appendLine("网络权限：未声明 INTERNET，应用无联网能力")
    }
}

class DiagnosticsViewModel(private val app: OfflineScannerApp) : ViewModel() {

    val entries = app.diagnostics.entries

    private val openCv = OpenCvRuntime.result
    private val onnxRuntime = OnnxRuntimeRuntime.current()

    val environment = DiagnosticEnvironment(
        appVersion = "离线扫描 v${BuildConfig.VERSION_NAME}",
        androidVersion = "Android ${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）",
        device = "${Build.MANUFACTURER} ${Build.MODEL}",
        abi = Build.SUPPORTED_ABIS.joinToString(" / "),
        openCvStatus = when {
            openCv == null -> "尚未初始化"
            openCv.success -> "已初始化 · v${openCv.version} · ${openCv.durationMs} ms"
            else -> "初始化失败：${openCv.error ?: "未知错误"} · ${openCv.durationMs} ms"
        },
        openCvReady = openCv?.success == true,
        onnxRuntimeStatus = when {
            onnxRuntime == null -> "尚未初始化"
            onnxRuntime.success ->
                "已初始化 · v${onnxRuntime.version} · ${onnxRuntime.durationMs} ms"

            else -> "初始化失败：${onnxRuntime.error ?: "未知错误"} · ${onnxRuntime.durationMs} ms"
        },
        onnxRuntimeReady = onnxRuntime?.success == true,
        crashHandlerEnabled = true,
    )

    fun buildReport(): String = app.diagnostics.buildReport(environment.asHeader())

    fun clearLogs() {
        app.diagnostics.clear()
    }

    companion object {
        fun factory(application: Application): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                DiagnosticsViewModel(application.applicationContext as OfflineScannerApp)
            }
        }
    }
}
