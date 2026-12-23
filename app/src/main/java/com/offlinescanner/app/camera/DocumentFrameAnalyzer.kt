package com.offlinescanner.app.camera

import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.offlinescanner.app.cv.DetectionResult
import com.offlinescanner.app.cv.DocumentDetector
import com.offlinescanner.app.cv.EdgeSegmenter
import com.offlinescanner.app.cv.OpenCvRuntime
import com.offlinescanner.app.debug.DiagnosticsLog
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * CameraX ImageAnalysis 分析器：
 * - 只使用低分辨率分析帧，绝不保存输入帧；
 * - 约 160ms 节流 + 忙时丢帧，避免每帧同时跑检测造成发热/卡顿；
 * - 先按 imageInfo.rotationDegrees 把帧旋转为正向，再交给 DocumentDetector；
 * - 每次检测耗时与策略/失败原因统计写入诊断（逐帧只进内存，不逐帧写盘）。
 */
class DocumentFrameAnalyzer(
    private val diagnostics: DiagnosticsLog,
    private val throttleMs: Long = 160L,
    private val segmenter: EdgeSegmenter? = null,
    private val onResult: (DetectionResult, Float) -> Unit,
) : ImageAnalysis.Analyzer {

    private val busy = AtomicBoolean(false)
    private val lastAnalysisAtMs = AtomicLong(0L)

    private var firstResultLogged = false
    private var lastStatsLogAtMs = 0L
    private var totalDetections = 0
    private var successfulDetections = 0
    private var maxContourRatioSeen = 0f
    private var lastContourRatio = 0f
    private var aiAttempts = 0
    private var aiHits = 0
    private var aiFallbacks = 0
    private var aiTotalDurationMs = 0L
    private val strategyHits = LinkedHashMap<String, Int>()
    private val failureCounts = LinkedHashMap<String, Int>()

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

            val result = DocumentDetector.detect(
                bitmap = uprightBitmap,
                maxWorkingDimension = 960,
                segmenter = segmenter,
            )
            val found = result.corners != null
            totalDetections++
            if (found) {
                successfulDetections++
                val key = result.strategy ?: "未知策略"
                strategyHits[key] = (strategyHits[key] ?: 0) + 1
            } else {
                val key = result.failure?.label ?: "未知原因"
                failureCounts[key] = (failureCounts[key] ?: 0) + 1
            }
            maxContourRatioSeen = max(maxContourRatioSeen, result.largestContourRatio)
            lastContourRatio = result.largestContourRatio
            if (result.aiAttempted) {
                aiAttempts++
                aiTotalDurationMs += result.aiDurationMs
                if (result.strategy?.startsWith("ai-") == true) {
                    aiHits++
                } else {
                    aiFallbacks++
                }
            }

            diagnostics.recordDetectionSample(result.durationMs, found)
            val summary = buildSummary()
            diagnostics.updateEdgeDetectionSummary(summary)

            val nowForLog = SystemClock.elapsedRealtime()
            if (!firstResultLogged) {
                firstResultLogged = true
                lastStatsLogAtMs = nowForLog
                if (found) {
                    diagnostics.info(
                        "Edge",
                        "实时找边首次成功：${result.frameWidth}×${result.frameHeight}，" +
                            "rotationDegrees=$rotationDegrees，策略=${result.strategy}，" +
                            "最大轮廓 ${(result.largestContourRatio * 100f).roundToInt()}%，" +
                            "检测耗时 ${result.durationMs} ms，共尝试 ${result.attempts} 条路径",
                    )
                } else {
                    diagnostics.warn(
                        "Edge",
                        "实时找边首次未找到：${result.frameWidth}×${result.frameHeight}，" +
                            "rotationDegrees=$rotationDegrees，主因=${result.failure?.label ?: "未知"}，" +
                            "最大轮廓 ${(result.largestContourRatio * 100f).roundToInt()}%，" +
                            "检测耗时 ${result.durationMs} ms，共尝试 ${result.attempts} 条路径；" +
                            "明细：${result.failureDetail ?: "无"}",
                    )
                }
            } else if (nowForLog - lastStatsLogAtMs >= STATS_LOG_INTERVAL_MS) {
                diagnostics.info("Edge", summary)
                lastStatsLogAtMs = nowForLog
            }

            onResult(
                result,
                uprightBitmap.width.toFloat() / uprightBitmap.height.toFloat().coerceAtLeast(1f),
            )
        } catch (t: Throwable) {
            if (!firstResultLogged) {
                firstResultLogged = true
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

    private fun buildSummary(): String = buildString {
        append("本次相机会话累计 $totalDetections 次：命中 $successfulDetections 次")
        if (strategyHits.isNotEmpty()) {
            append("；策略命中 ")
            append(strategyHits.entries.joinToString("、") { "${it.key}=${it.value}" })
        }
        if (failureCounts.isNotEmpty()) {
            append("；失败原因 ")
            append(failureCounts.entries.joinToString("、") { "${it.key}=${it.value}" })
        }
        append("；本轮最大轮廓面积占比 ${(maxContourRatioSeen * 100f).roundToInt()}%")
        append("，最近一次 ${(lastContourRatio * 100f).roundToInt()}%")
        if (aiAttempts > 0) {
            val avgAiMs = aiTotalDurationMs / aiAttempts
            append("；AI 找边尝试 $aiAttempts 次：命中 $aiHits，OpenCV 兜底 $aiFallbacks，平均推理 $avgAiMs ms")
        } else {
            append("；AI 找边未启用（仅阶段 2.5 OpenCV 多策略）")
        }
    }

    private fun rotateToUpright(source: Bitmap, rotationDegrees: Int): Bitmap {
        val normalized = ((rotationDegrees % 360) + 360) % 360
        if (normalized == 0) return source
        val matrix = Matrix().apply { postRotate(normalized.toFloat()) }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    private companion object {
        const val STATS_LOG_INTERVAL_MS = 8_000L
    }
}
