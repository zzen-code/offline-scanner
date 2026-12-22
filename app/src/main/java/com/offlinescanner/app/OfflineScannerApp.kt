package com.offlinescanner.app

import android.app.Application
import android.os.Build
import com.offlinescanner.app.data.ScanRepository
import com.offlinescanner.app.debug.DiagnosticsLog
import java.io.File

class OfflineScannerApp : Application() {

    lateinit var diagnostics: DiagnosticsLog
        private set

    lateinit var repository: ScanRepository
        private set

    override fun onCreate() {
        super.onCreate()
        diagnostics = DiagnosticsLog(File(File(filesDir, "diagnostics"), "diagnostics.json"))
        // 全局异常捕获必须在其他组件之前安装，确保启动期崩溃也能落盘。
        diagnostics.installCrashHandler()
        repository = ScanRepository(this, diagnostics)
        diagnostics.info(
            "App",
            "应用启动：离线扫描 v${BuildConfig.VERSION_NAME}，Android API ${Build.VERSION.SDK_INT}，" +
                "OpenCV=未接入（阶段二）",
        )
    }
}
