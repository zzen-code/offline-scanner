package com.offlinescanner.app.cv

import android.graphics.Bitmap
import com.offlinescanner.app.data.NormalizedPoint
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfInt
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class DetectionFailure(val label: String) {
    NO_CONTOUR("无足够大轮廓（<8%）"),
    AREA_FILTERED("轮廓面积不在 8%～95%"),
    APPROX_FAILED("顶点数≠4 且无法简化"),
    GEOMETRY_REJECTED("凸性/退化/方向校验被拒"),
    ASPECT_REJECTED("长宽比被拒"),
}

data class DetectionResult(
    val corners: List<NormalizedPoint>?,
    val durationMs: Long,
    val frameWidth: Int,
    val frameHeight: Int,
    val strategy: String? = null,
    val failure: DetectionFailure? = null,
    val failureDetail: String? = null,
    val largestContourRatio: Float = 0f,
    val attempts: Int = 0,
    /** 本帧是否尝试过 AI 找边（无论 AI 是否命中）。 */
    val aiAttempted: Boolean = false,
    /** AI 找边推理耗时，供诊断统计平均耗时。 */
    val aiDurationMs: Long = 0L,
)

/**
 * 文档四边形检测（阶段 2.5 增强召回版本）。
 *
 * 逐条按优先级尝试，命中第一个合理四边形立即返回：
 *  1. 灰度 + 高斯 + 双边去噪 → 中位数自适应 + 多组 Canny → 闭运算 → 凸包 → 多 epsilon 近似；
 *  2. LAB L 亮度自适应阈值/ Otsu → 闭运算 → 凸包 → 多 epsilon（>4 点用最小耳面积损失简化）；
 *  3. HSV S 饱和度 Otsu（低饱和纸面 / 高饱和背景）与灰度梯度幅值通道兜底。
 *
 * 每次失败都会记录具体阶段、尝试过的策略与最大轮廓面积占比，供诊断日志定位。
 * 所有 Mat / MatOfPoint 均在 finally 中释放。
 */
object DocumentDetector {

    const val MIN_AREA_RATIO = 0.08f
    const val MAX_AREA_RATIO = 0.95f
    const val MAX_ASPECT_RATIO = 4.0f
    const val DEFAULT_WORKING_DIMENSION = 960
    private const val MAX_CONTOURS_TO_INSPECT = 12
    private const val MAX_FAILURE_DETAIL_LENGTH = 1800
    private val EPSILONS = doubleArrayOf(0.012, 0.018, 0.025, 0.035, 0.05, 0.07, 0.09)

    private data class GeometryQuad(
        val corners: List<NormalizedPoint>,
        val areaRatio: Float,
        val epsilon: Double,
        val vertexCount: Int,
    )

    private data class SuccessQuad(
        val corners: List<NormalizedPoint>,
        val areaRatio: Float,
        val strategy: String,
        val vertexCount: Int,
    )

    private data class AttemptResult(
        val strategy: String,
        val failure: DetectionFailure,
        val maxAreaRatio: Float,
        val note: String?,
    )

    private class DetectionRun {
        val failures = mutableListOf<AttemptResult>()
        var success: SuccessQuad? = null
        var attempts: Int = 0
        var maxAreaRatio: Float = 0f
    }

    private class FailureTracker {
        var maxAreaRatio: Float = 0f
            private set
        private var primary: DetectionFailure? = null
        private val notes = mutableListOf<String>()

        fun observeContour(areaRatio: Float) {
            if (areaRatio > maxAreaRatio) maxAreaRatio = areaRatio
            when {
                areaRatio < MIN_AREA_RATIO -> record(DetectionFailure.NO_CONTOUR)
                areaRatio > MAX_AREA_RATIO -> record(DetectionFailure.AREA_FILTERED)
            }
        }

        fun record(failure: DetectionFailure, note: String? = null) {
            if (primary == null || failure.ordinal > primary!!.ordinal) {
                primary = failure
            }
            if (!note.isNullOrBlank() && note !in notes && notes.size < 3) {
                notes += note
            }
        }

        fun primaryFailure(): DetectionFailure = primary ?: DetectionFailure.NO_CONTOUR

        fun noteText(): String = notes.joinToString("；")
    }

    fun detect(
        bitmap: Bitmap,
        maxWorkingDimension: Int = DEFAULT_WORKING_DIMENSION,
        segmenter: EdgeSegmenter? = null,
    ): DetectionResult {
        val startNs = System.nanoTime()
        val run = DetectionRun()
        var aiAttempted = false
        var aiDurationMs = 0L
        var aiNote: String? = null

        // 阶段三：AI 显著性分割优先，产出可靠的纸张四边形时直接返回；
        // 没模型、模型异常或几何不合理时，完整保留阶段 2.5 的 OpenCV 多策略兜底。
        if (segmenter != null) {
            val aiStartNs = System.nanoTime()
            val aiResult = try {
                segmenter.detect(bitmap)
            } catch (t: Throwable) {
                aiNote = "AI 异常：${t.message ?: t.javaClass.simpleName}"
                null
            }
            aiAttempted = aiResult?.attempted ?: true
            if (aiAttempted) run.attempts = 1
            aiDurationMs = if (aiResult != null) {
                aiResult.durationMs
            } else if (aiAttempted) {
                (System.nanoTime() - aiStartNs) / 1_000_000L
            } else {
                0L
            }
            val candidate = aiResult?.corners
            if (candidate != null && candidate.size == 4) {
                val ordered = DocumentGeometry.orderCorners(candidate)
                val area = DocumentGeometry.quadArea(ordered)
                val valid = DocumentGeometry.isValidQuad(ordered, MIN_AREA_RATIO) &&
                    area <= MAX_AREA_RATIO &&
                    DocumentGeometry.isReasonableAspect(
                        ordered,
                        bitmap.width,
                        bitmap.height,
                        MAX_ASPECT_RATIO,
                    )
                if (valid) {
                    val durationMs = (System.nanoTime() - startNs) / 1_000_000L
                    return DetectionResult(
                        corners = ordered,
                        durationMs = durationMs,
                        frameWidth = bitmap.width,
                        frameHeight = bitmap.height,
                        strategy = aiResult.strategy ?: "ai-segmenter",
                        failure = null,
                        failureDetail = null,
                        largestContourRatio = area,
                        attempts = 1,
                        aiAttempted = true,
                        aiDurationMs = aiDurationMs,
                    )
                }
                aiNote = "AI 四边形未通过面积/凸性/长宽比校验"
            } else {
                aiNote = aiResult?.detail
                    ?: if (aiAttempted) "AI 未给出有效四边形" else null
            }
        }

        val rgba = Mat()
        val working = Mat()
        var bgr: Mat? = null
        var smoothGray: Mat? = null
        try {
            Utils.bitmapToMat(bitmap, rgba)
            val longest = max(rgba.cols(), rgba.rows())
            if (maxWorkingDimension > 0 && longest > maxWorkingDimension) {
                val scale = maxWorkingDimension.toDouble() / longest.toDouble()
                Imgproc.resize(
                    rgba,
                    working,
                    Size(
                        (rgba.cols() * scale).roundToInt().coerceAtLeast(1).toDouble(),
                        (rgba.rows() * scale).roundToInt().coerceAtLeast(1).toDouble(),
                    ),
                    0.0,
                    0.0,
                    Imgproc.INTER_AREA,
                )
            } else {
                rgba.copyTo(working)
            }

            val bgrMat = Mat()
            bgr = bgrMat
            Imgproc.cvtColor(working, bgrMat, Imgproc.COLOR_RGBA2BGR)
            val grayMat = preprocessGray(bgrMat)
            smoothGray = grayMat

            tryCanny(grayMat, run)
            if (run.success == null) tryLuminance(bgrMat, run)
            if (run.success == null) trySaturation(bgrMat, run)
            if (run.success == null) tryGradient(grayMat, run)
        } finally {
            smoothGray?.release()
            bgr?.release()
            working.release()
            rgba.release()
        }

        val durationMs = (System.nanoTime() - startNs) / 1_000_000L
        val success = run.success
        if (success != null) {
            return DetectionResult(
                corners = success.corners,
                durationMs = durationMs,
                frameWidth = bitmap.width,
                frameHeight = bitmap.height,
                strategy = success.strategy,
                failure = null,
                failureDetail = null,
                largestContourRatio = max(run.maxAreaRatio, success.areaRatio),
                attempts = run.attempts,
                aiAttempted = aiAttempted,
                aiDurationMs = aiDurationMs,
            )
        }

        val primaryFailure = run.failures
            .map { it.failure }
            .maxByOrNull { it.ordinal }
            ?: DetectionFailure.NO_CONTOUR
        val openCvDetail = run.failures.joinToString("；") { item ->
            val note = item.note?.takeIf { it.isNotBlank() }?.let { "，$it" } ?: ""
            "${item.strategy} → ${item.failure.label}（最大轮廓 ${(item.maxAreaRatio * 100f).roundToInt()}%$note）"
        }
        val detail = buildString {
            if (aiAttempted && !aiNote.isNullOrBlank()) {
                append("AI 找边：")
                append(aiNote)
                append("；")
            }
            append(openCvDetail)
        }.take(MAX_FAILURE_DETAIL_LENGTH)

        return DetectionResult(
            corners = null,
            durationMs = durationMs,
            frameWidth = bitmap.width,
            frameHeight = bitmap.height,
            strategy = null,
            failure = primaryFailure,
            failureDetail = detail.ifBlank { null },
            largestContourRatio = run.maxAreaRatio,
            attempts = run.attempts,
            aiAttempted = aiAttempted,
            aiDurationMs = aiDurationMs,
        )
    }

    private fun preprocessGray(bgr: Mat): Mat {
        val gray = Mat()
        val gaussian = Mat()
        val smooth = Mat()
        try {
            Imgproc.cvtColor(bgr, gray, Imgproc.COLOR_BGR2GRAY)
            Imgproc.GaussianBlur(gray, gaussian, Size(5.0, 5.0), 0.0)
            Imgproc.bilateralFilter(gaussian, smooth, 5, 45.0, 45.0)
            return smooth
        } catch (t: Throwable) {
            smooth.release()
            throw t
        } finally {
            gray.release()
            gaussian.release()
        }
    }

    private fun tryCanny(gray: Mat, run: DetectionRun) {
        val median = medianGray(gray)
        val autoLow = max(10.0, median * 0.5)
        val autoHigh = min(255.0, max(autoLow + 25.0, median * 1.0))
        val pairs = linkedSetOf(
            autoLow to autoHigh,
            30.0 to 90.0,
            55.0 to 160.0,
            20.0 to 60.0,
        )
        val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(5.0, 5.0))
        try {
            for ((low, high) in pairs) {
                if (run.success != null) break
                val edges = Mat()
                try {
                    Imgproc.Canny(gray, edges, low, high, 3, true)
                    val strategy = "canny(${low.roundToInt()}/${high.roundToInt()},median=$median)"
                    if (tryMask(
                            mask = edges,
                            width = gray.cols(),
                            height = gray.rows(),
                            kernel = kernel,
                            closeIterations = 2,
                            retrievalMode = Imgproc.RETR_LIST,
                            strategy = strategy,
                            run = run,
                        )
                    ) {
                        break
                    }
                } finally {
                    edges.release()
                }
            }
        } finally {
            kernel.release()
        }
    }

    private fun tryLuminance(bgr: Mat, run: DetectionRun) {
        val lab = Mat()
        val luma = Mat()
        val smooth = Mat()
        val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(9.0, 9.0))
        try {
            Imgproc.cvtColor(bgr, lab, Imgproc.COLOR_BGR2Lab)
            Core.extractChannel(lab, luma, 0)
            Imgproc.GaussianBlur(luma, smooth, Size(5.0, 5.0), 0.0)

            val minSide = min(smooth.cols(), smooth.rows())
            val block = oddBlockSize(minSide, preferred = 51)
            val adaptive = Mat()
            try {
                Imgproc.adaptiveThreshold(
                    smooth,
                    adaptive,
                    255.0,
                    Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C,
                    Imgproc.THRESH_BINARY,
                    block,
                    8.0,
                )
                if (tryMask(
                        mask = adaptive,
                        width = smooth.cols(),
                        height = smooth.rows(),
                        kernel = kernel,
                        closeIterations = 1,
                        retrievalMode = Imgproc.RETR_EXTERNAL,
                        strategy = "luma-adaptive(block=$block,C=8)",
                        run = run,
                    )
                ) {
                    return
                }
            } finally {
                adaptive.release()
            }

            val otsu = Mat()
            try {
                Imgproc.threshold(
                    smooth,
                    otsu,
                    0.0,
                    255.0,
                    Imgproc.THRESH_BINARY or Imgproc.THRESH_OTSU,
                )
                tryMask(
                    mask = otsu,
                    width = smooth.cols(),
                    height = smooth.rows(),
                    kernel = kernel,
                    closeIterations = 1,
                    retrievalMode = Imgproc.RETR_EXTERNAL,
                    strategy = "luma-otsu",
                    run = run,
                )
            } finally {
                otsu.release()
            }
        } finally {
            kernel.release()
            smooth.release()
            luma.release()
            lab.release()
        }
    }

    private fun trySaturation(bgr: Mat, run: DetectionRun) {
        val hsv = Mat()
        val sat = Mat()
        val smooth = Mat()
        val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(9.0, 9.0))
        try {
            Imgproc.cvtColor(bgr, hsv, Imgproc.COLOR_BGR2HSV)
            Core.extractChannel(hsv, sat, 1)
            Imgproc.GaussianBlur(sat, smooth, Size(5.0, 5.0), 0.0)

            val lowSatPaper = Mat()
            try {
                // 白纸饱和度低：Otsu 反向后低饱和区域成为白色前景。
                Imgproc.threshold(
                    smooth,
                    lowSatPaper,
                    0.0,
                    255.0,
                    Imgproc.THRESH_BINARY_INV or Imgproc.THRESH_OTSU,
                )
                if (tryMask(
                        mask = lowSatPaper,
                        width = smooth.cols(),
                        height = smooth.rows(),
                        kernel = kernel,
                        closeIterations = 1,
                        retrievalMode = Imgproc.RETR_EXTERNAL,
                        strategy = "saturation-otsu-inv",
                        run = run,
                    )
                ) {
                    return
                }
            } finally {
                lowSatPaper.release()
            }

            val coloredPaper = Mat()
            try {
                Imgproc.threshold(
                    smooth,
                    coloredPaper,
                    0.0,
                    255.0,
                    Imgproc.THRESH_BINARY or Imgproc.THRESH_OTSU,
                )
                tryMask(
                    mask = coloredPaper,
                    width = smooth.cols(),
                    height = smooth.rows(),
                    kernel = kernel,
                    closeIterations = 1,
                    retrievalMode = Imgproc.RETR_EXTERNAL,
                    strategy = "saturation-otsu",
                    run = run,
                )
            } finally {
                coloredPaper.release()
            }
        } finally {
            kernel.release()
            smooth.release()
            sat.release()
            hsv.release()
        }
    }

    private fun tryGradient(gray: Mat, run: DetectionRun) {
        val gx = Mat()
        val gy = Mat()
        val gxAbs = Mat()
        val gyAbs = Mat()
        val gradient = Mat()
        val mask = Mat()
        val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(9.0, 9.0))
        try {
            Imgproc.Sobel(gray, gx, CvType.CV_16S, 1, 0, 3)
            Imgproc.Sobel(gray, gy, CvType.CV_16S, 0, 1, 3)
            Core.convertScaleAbs(gx, gxAbs)
            Core.convertScaleAbs(gy, gyAbs)
            Core.addWeighted(gxAbs, 0.5, gyAbs, 0.5, 0.0, gradient)
            Imgproc.GaussianBlur(gradient, gradient, Size(3.0, 3.0), 0.0)
            Imgproc.threshold(
                gradient,
                mask,
                0.0,
                255.0,
                Imgproc.THRESH_BINARY or Imgproc.THRESH_OTSU,
            )
            tryMask(
                mask = mask,
                width = gray.cols(),
                height = gray.rows(),
                kernel = kernel,
                closeIterations = 2,
                retrievalMode = Imgproc.RETR_EXTERNAL,
                strategy = "gradient-otsu",
                run = run,
            )
        } finally {
            kernel.release()
            mask.release()
            gradient.release()
            gyAbs.release()
            gxAbs.release()
            gy.release()
            gx.release()
        }
    }

    private fun tryMask(
        mask: Mat,
        width: Int,
        height: Int,
        kernel: Mat,
        closeIterations: Int,
        retrievalMode: Int,
        strategy: String,
        run: DetectionRun,
    ): Boolean {
        val tracker = FailureTracker()
        Imgproc.morphologyEx(mask, mask, Imgproc.MORPH_CLOSE, kernel, Point(-1.0, -1.0), closeIterations)
        val quad = findQuadInMask(mask, width, height, tracker, retrievalMode)
        run.attempts++
        if (quad != null) {
            run.maxAreaRatio = max(run.maxAreaRatio, quad.areaRatio)
            run.success = SuccessQuad(
                corners = quad.corners,
                areaRatio = quad.areaRatio,
                strategy = "$strategy(eps=${quad.epsilon},vertices=${quad.vertexCount})",
                vertexCount = quad.vertexCount,
            )
            return true
        }
        run.maxAreaRatio = max(run.maxAreaRatio, tracker.maxAreaRatio)
        run.failures += AttemptResult(
            strategy = strategy,
            failure = tracker.primaryFailure(),
            maxAreaRatio = tracker.maxAreaRatio,
            note = tracker.noteText().takeIf { it.isNotBlank() },
        )
        return false
    }

    private fun findQuadInMask(
        mask: Mat,
        width: Int,
        height: Int,
        tracker: FailureTracker,
        retrievalMode: Int,
    ): GeometryQuad? {
        if (width <= 0 || height <= 0) return null
        val frameArea = width.toDouble() * height.toDouble()
        val contours = ArrayList<MatOfPoint>()
        val hierarchy = Mat()
        try {
            Imgproc.findContours(mask, contours, hierarchy, retrievalMode, Imgproc.CHAIN_APPROX_SIMPLE)
            if (contours.isEmpty()) {
                tracker.record(DetectionFailure.NO_CONTOUR)
                return null
            }

            val sorted = contours.sortedByDescending { Imgproc.contourArea(it) }
            for ((index, contour) in sorted.withIndex()) {
                val area = Imgproc.contourArea(contour)
                val areaRatio = (area / frameArea).toFloat()
                tracker.observeContour(areaRatio)
                if (index >= MAX_CONTOURS_TO_INSPECT) continue
                if (areaRatio < MIN_AREA_RATIO || areaRatio > MAX_AREA_RATIO) continue

                val contourPoints = contour.toArray()
                if (contourPoints.size < 4) {
                    tracker.record(DetectionFailure.APPROX_FAILED, "轮廓点数<4")
                    continue
                }

                val hullIndices = MatOfInt()
                var hullCurve: MatOfPoint2f? = null
                try {
                    Imgproc.convexHull(contour, hullIndices)
                    val hullPoints = hullIndices.toArray().toList()
                        .mapNotNull { index -> contourPoints.getOrNull(index) }
                    if (hullPoints.size < 4) {
                        tracker.record(DetectionFailure.APPROX_FAILED, "凸包点数<4")
                        continue
                    }
                    val curve = MatOfPoint2f(*hullPoints.toTypedArray())
                    hullCurve = curve
                    val perimeter = Imgproc.arcLength(curve, true)
                    var lastVertexCount = -1

                    for (epsilon in EPSILONS) {
                        val approx = MatOfPoint2f()
                        try {
                            Imgproc.approxPolyDP(curve, approx, epsilon * perimeter, true)
                            val vertexCount = approx.total().toInt()
                            lastVertexCount = vertexCount
                            if (vertexCount < 4) continue

                            var normalized: List<NormalizedPoint>? = null
                            when {
                                vertexCount == 4 -> {
                                    normalized = approx.toArray().map { point ->
                                        NormalizedPoint(
                                            x = (point.x / width).toFloat(),
                                            y = (point.y / height).toFloat(),
                                        )
                                    }
                                }

                                vertexCount in 5..12 -> {
                                    val raw = approx.toArray().map { point ->
                                        NormalizedPoint(
                                            x = (point.x / width).toFloat(),
                                            y = (point.y / height).toFloat(),
                                        )
                                    }
                                    normalized = DocumentGeometry.simplifyPolygonToQuad(raw, minArea = 0f)
                                    if (normalized == null) {
                                        tracker.record(
                                            DetectionFailure.APPROX_FAILED,
                                            "$vertexCount 顶点无法简化为四边形",
                                        )
                                    }
                                }

                                else -> {
                                    if (epsilon == EPSILONS.last()) {
                                        tracker.record(
                                            DetectionFailure.APPROX_FAILED,
                                            "顶点数=$vertexCount",
                                        )
                                    }
                                }
                            }

                            if (normalized != null) {
                                val ordered = DocumentGeometry.orderCorners(normalized)
                                if (!DocumentGeometry.isValidQuad(ordered, MIN_AREA_RATIO)) {
                                    tracker.record(
                                        DetectionFailure.GEOMETRY_REJECTED,
                                        "四边形几何/面积校验失败(顶点数=$vertexCount)",
                                    )
                                    continue
                                }
                                if (DocumentGeometry.sharesImageBorderEdge(ordered)) {
                                    tracker.record(
                                        DetectionFailure.GEOMETRY_REJECTED,
                                        "相邻角点共用画面边框(顶点数=$vertexCount)",
                                    )
                                    continue
                                }
                                if (!DocumentGeometry.isReasonableAspect(ordered, width, height, MAX_ASPECT_RATIO)) {
                                    tracker.record(
                                        DetectionFailure.ASPECT_REJECTED,
                                        "长宽比超过 ${MAX_ASPECT_RATIO}x(顶点数=$vertexCount)",
                                    )
                                    continue
                                }
                                return GeometryQuad(ordered, areaRatio, epsilon, vertexCount)
                            }
                        } finally {
                            approx.release()
                        }
                    }

                    if (lastVertexCount in 0..3) {
                        tracker.record(DetectionFailure.APPROX_FAILED, "顶点数=$lastVertexCount")
                    }
                } finally {
                    hullCurve?.release()
                    hullIndices.release()
                }
            }
        } finally {
            hierarchy.release()
            contours.forEach { contour -> runCatching { contour.release() } }
        }
        return null
    }

    private fun medianGray(gray: Mat): Int {
        val histogram = IntArray(256)
        val cols = gray.cols()
        val row = ByteArray(cols)
        for (r in 0 until gray.rows()) {
            gray.get(r, 0, row)
            for (value in row) {
                histogram[value.toInt() and 0xFF]++
            }
        }
        val total = gray.rows().toLong() * cols.toLong()
        if (total <= 0L) return 128
        val target = (total / 2L).coerceAtLeast(1L)
        var cumulative = 0L
        for (value in 0..255) {
            cumulative += histogram[value]
            if (cumulative >= target) return value
        }
        return 255
    }

    private fun oddBlockSize(minSide: Int, preferred: Int): Int {
        val maxOdd = when {
            minSide <= 3 -> 3
            minSide % 2 == 1 -> minSide
            else -> minSide - 1
        }
        val preferredOdd = if (preferred % 2 == 0) preferred + 1 else preferred
        val chosen = min(preferredOdd, maxOdd).coerceAtLeast(3)
        return if (chosen % 2 == 0) chosen - 1 else chosen
    }
}
