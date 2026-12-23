package com.offlinescanner.app.camera

import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.offlinescanner.app.cv.DetectionResult
import com.offlinescanner.app.cv.DocumentDetector
import com.offlinescanner.app.cv.OpenCvRuntime
import com.offlinescanner.app.debug.DiagnosticsLog
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * CameraX ImageAnalysis 分析器：
 * - 只使用低分辨率分析帧，绝不保存输入帧；
 * - 约 160ms 节流 + 忙时丢帧，避免每帧同时跑检测造成发热/卡顿；
 * - 先按 imageInfo.rotationDegrees 把帧旋转为正向，再交给 DocumentDetector；
 * - 每次检测耗时记入诊断报告的内存采样，不逐帧写盘。
 */
class DocumentFrameAnalyzer(
    private val diagnostics: DiagnosticsLog,
    private val throttleMs: Long = 160L,
    private val onResult: (DetectionResult, Float) -> Unit,
) : ImageAnalysis.Analyzer {

    private val busy = AtomicBoolean(false)
    private val lastAnalysisAtMs = AtomicLong(0L)

    @Volatile
    private var firstLogWritten = false

    override fun analyze(image: ImageProxy) {
        if (!OpenCvRuntime.isReady()) {
            image.close()
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (now - lastAnalysisAtMs.get() < throttleMs || !busy.compareAndSet(false, true)) {
            image.close()
            return
        }
        lastAnalysisAtMs.set(now)

        var rawBitmap: Bitmap? = null
        var uprightBitmap: Bitmap? = null
        try {
            val rotationDegrees = image.imageInfo.rotationDegrees
            rawBitmap = image.toBitmap()
            uprightBitmap = rotateToUpright(rawBitmap, rotationDegrees)

            val result = DocumentDetector.detect(uprightBitmap, maxWorkingDimension = 800)
            diagnostics.recordDetectionSample(result.durationMs, result.corners != null)
            if (!firstLogWritten) {
                firstLogWritten = true
                if (result.corners != null) {
                    diagnostics.info(
                        "Edge",
                        "实时找边首次成功：${result.frameWidth}×${result.frameHeight}，" +
                            "rotationDegrees=$rotationDegrees，检测耗时 ${result.durationMs} ms",
                    )
                } else {
                    diagnostics.warn(
                        "Edge",
                        "实时找边首次未找到文档（${result.frameWidth}×${result.frameHeight}，" +
                            "rotationDegrees=$rotationDegrees，耗时 ${result.durationMs} ms），可拍摄后手动调整四角",
                    )
                }
            }

            onResult(
                result,
                uprightBitmap.width.toFloat() / uprightBitmap.height.toFloat().coerceAtLeast(1f),
            )
        } catch (t: Throwable) {
            if (!firstLogWritten) {
                firstLogWritten = true
                diagnostics.error("Edge", "实时找边异常，后续帧将继续尝试", t)
            }
        } finally {
            if (uprightBitmap != null && uprightBitmap !== rawBitmap) {
                uprightBitmap.recycle()
            }
            rawBitmap?.recycle()
            image.close()
            busy.set(false)
        }
    }

    private fun rotateToUpright(source: Bitmap, rotationDegrees: Int): Bitmap {
        val normalized = ((rotationDegrees % 360) + 360) % 360
        if (normalized == 0) return source
        val matrix = Matrix().apply { postRotate(normalized.toFloat()) }
        val rotated = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        return rotated
    }
}
