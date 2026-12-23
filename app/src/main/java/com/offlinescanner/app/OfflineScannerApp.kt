package com.offlinescanner.app

import android.app.Application
import android.os.Build
import com.offlinescanner.app.cv.OnnxDocumentSegmenter
import com.offlinescanner.app.cv.OpenCvRuntime
import com.offlinescanner.app.data.ScanRepository
import com.offlinescanner.app.debug.DiagnosticsLog
import com.offlinescanner.app.inference.OnnxRuntimeRuntime
import com.offlinescanner.app.ocr.OcrEngine
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import java.io.File

class OfflineScannerApp : Application() {

    lateinit var diagnostics: DiagnosticsLog
        private set

    lateinit var repository: ScanRepository
        private set

    /** OCR 与 AI 找边共享同一个 ONNX Runtime 环境，模型在首次使用时才加载。 */
    val ocrEngine: OcrEngine by lazy { OcrEngine(this, diagnostics) }

    val aiEdgeSegmenter: OnnxDocumentSegmenter by lazy {
        OnnxDocumentSegmenter(this, diagnostics)
    }

    override fun onCreate() {
        super.onCreate()
        diagnostics = DiagnosticsLog(File(File(filesDir, "diagnostics"), "diagnostics.json"))
        // 全局异常捕获必须在其他组件之前安装，确保启动期崩溃也能落盘。
        diagnostics.installCrashHandler()
        PDFBoxResourceLoader.init(this)
        val openCv = OpenCvRuntime.initialize(diagnostics)
        val onnx = OnnxRuntimeRuntime.initialize(diagnostics)
        repository = ScanRepository(this, diagnostics)
        diagnostics.info(
            "App",
            "应用启动：离线扫描 v${BuildConfig.VERSION_NAME}，Android API ${Build.VERSION.SDK_INT}，" +
                (
                    if (openCv.success) {
                        "OpenCV v${openCv.version} 初始化成功（${openCv.durationMs} ms）"
                    } else {
                        "OpenCV v${openCv.version} 初始化失败"
                    }
                    ) +
                "，" +
                (
                    if (onnx.success) {
                        "ONNX Runtime v${onnx.version} 初始化成功（${onnx.durationMs} ms）"
                    } else {
                        "ONNX Runtime 初始化失败（${onnx.error ?: "未知错误"}）"
                    }
                    ),
        )
    }
}
