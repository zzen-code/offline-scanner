package com.offlinescanner.app.ui.logs

import android.app.Application
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.offlinescanner.app.BuildConfig
import com.offlinescanner.app.OfflineScannerApp

data class DiagnosticEnvironment(
    val appVersion: String,
    val androidVersion: String,
    val device: String,
    val abi: String,
    val openCvStatus: String,
    val crashHandlerEnabled: Boolean,
) {
    fun asHeader(): String = buildString {
        appendLine("应用版本：$appVersion")
        appendLine("系统版本：$androidVersion")
        appendLine("设备型号：$device")
        appendLine("支持 ABI：$abi")
        appendLine("OpenCV 初始化状态：$openCvStatus")
        appendLine("全局异常捕获：${if (crashHandlerEnabled) "已启用" else "未启用"}")
        appendLine("网络权限：未声明 INTERNET，应用无联网能力")
    }
}

class DiagnosticsViewModel(private val app: OfflineScannerApp) : ViewModel() {

    val entries = app.diagnostics.entries

    val environment = DiagnosticEnvironment(
        appVersion = "离线扫描 v${BuildConfig.VERSION_NAME}",
        androidVersion = "Android ${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）",
        device = "${Build.MANUFACTURER} ${Build.MODEL}",
        abi = Build.SUPPORTED_ABIS.joinToString(" / "),
        // 阶段一尚未引入 OpenCV，明确显示“未接入”，不伪造初始化成功状态。
        openCvStatus = "未接入（阶段二接入）",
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
