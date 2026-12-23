package com.offlinescanner.app.cv

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.graphics.Bitmap
import com.offlinescanner.app.data.NormalizedPoint
import com.offlinescanner.app.debug.DiagnosticsLog
import com.offlinescanner.app.inference.AssetModelStore
import com.offlinescanner.app.inference.BundledModels
import com.offlinescanner.app.inference.OnnxRuntimeRuntime
import org.opencv.android.Utils
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfInt
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.io.IOException
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 轻量 U²-Netp 显著性分割找边（320×320 输入，约 4.4 MB ONNX 权重）。
 *
 * 它只负责在“纸张/桌面颜色接近、阴影较重”时给出候选纸张区域：
 * - 先做 ImageNet 均值方差归一化，输出 320×320 显著性图；
 * - 阈值化后取最大轮廓，凸包 + 多 epsilon 近似为四边形；
 * - 最终仍由 DocumentDetector 校验面积/长宽比/凸性，失败则回退阶段 2.5 的 OpenCV 多策略链。
 *
 * 模型或推理失败会记录一次诊断并禁用 AI，后续帧直接走 OpenCV，不会伪造识别结果。
 */
class OnnxDocumentSegmenter(
    context: Context,
    private val diagnostics: DiagnosticsLog,
) : EdgeSegmenter {

    private val appContext = context.applicationContext
    private val modelStore = AssetModelStore(appContext, diagnostics)
    private val lock = Any()

    private var session: OrtSession? = null
    private var inputName = ""
    private var ready = false
    @Volatile
    private var disabled = false

    override fun detect(bitmap: Bitmap): EdgeSegmentResult {
        if (disabled || bitmap.width < 8 || bitmap.height < 8) {
            return EdgeSegmentResult(null, 0L, detail = "AI 找边不可用", attempted = false)
        }
        synchronized(lock) {
            val startNs = System.nanoTime()
            var rgba: Mat? = null
            var rgb: Mat? = null
            var resized: Mat? = null
            var mask: Mat? = null
            var workMask: Mat? = null
            try {
                if (!ready && !ensureInitializedLocked()) {
                    return EdgeSegmentResult(
                        null,
                        0L,
                        detail = "AI 找边模型初始化失败",
                        attempted = false,
                    )
                }
                val env = OnnxRuntimeRuntime.environment()
                val currentSession = session ?: throw IOException("AI 找边模型尚未加载")

                val rgbaMat = Mat()
                rgba = rgbaMat
                Utils.bitmapToMat(bitmap, rgbaMat)
                val rgbMat = Mat()
                rgb = rgbMat
                Imgproc.cvtColor(rgbaMat, rgbMat, Imgproc.COLOR_RGBA2RGB)
                val resizedMat = Mat()
                resized = resizedMat
                Imgproc.resize(
                    rgbMat,
                    resizedMat,
                    Size(U2NET_INPUT.toDouble(), U2NET_INPUT.toDouble()),
                    0.0,
                    0.0,
                    Imgproc.INTER_AREA,
                )
                val input = nchwInput(resizedMat)
                val output = runSession(env, currentSession, input)
                if (output.shape.size != 4 || output.shape[1] != 1L) {
                    throw IOException("U2-Netp 输出形状异常：${output.shape.contentToString()}")
                }
                val outH = output.shape[2].toInt()
                val outW = output.shape[3].toInt()
                if (outH <= 0 || outW <= 0 || output.data.size < outH * outW) {
                    throw IOException("U2-Netp 输出为空")
                }
                var minValue = Float.POSITIVE_INFINITY
                var maxValue = Float.NEGATIVE_INFINITY
                for (i in 0 until outH * outW) {
                    val value = output.data[i]
                    if (value < minValue) minValue = value
                    if (value > maxValue) maxValue = value
                }
                val range = maxValue - minValue
                if (!range.isFinite() || range <= 1e-8f) {
                    return EdgeSegmentResult(null, (System.nanoTime() - startNs) / 1_000_000L, detail = "显著性图无有效范围")
                }
                for (i in 0 until outH * outW) {
                    output.data[i] = ((output.data[i] - minValue) / range).coerceIn(0f, 1f)
                }
                val maskMat = Mat(outH, outW, CvType.CV_32FC1)
                mask = maskMat
                maskMat.put(0, 0, output.data.copyOf(outH * outW))

                val workW = (bitmap.width.toFloat() / max(bitmap.width, bitmap.height) * WORK_LONG_EDGE)
                    .roundToInt().coerceAtLeast(32)
                val workH = (bitmap.height.toFloat() / max(bitmap.width, bitmap.height) * WORK_LONG_EDGE)
                    .roundToInt().coerceAtLeast(32)
                val resizedMask = Mat()
                workMask = resizedMask
                Imgproc.resize(maskMat, resizedMask, Size(workW.toDouble(), workH.toDouble()), 0.0, 0.0, Imgproc.INTER_LINEAR)
                val binary = Mat()
                var closeKernel: Mat? = null
                var openKernel: Mat? = null
                var hierarchy: Mat? = null
                val contours = ArrayList<MatOfPoint>()
                try {
                    val bytes = ByteArray(workW * workH)
                    val row = FloatArray(workW)
                    for (y in 0 until workH) {
                        resizedMask.get(y, 0, row)
                        val offset = y * workW
                        for (x in 0 until workW) {
                            bytes[offset + x] = if (row[x] >= MASK_THRESHOLD) 255.toByte() else 0
                        }
                    }
                    binary.put(0, 0, bytes)
                    closeKernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(9.0, 9.0))
                    openKernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(5.0, 5.0))
                    Imgproc.morphologyEx(binary, binary, Imgproc.MORPH_CLOSE, closeKernel)
                    Imgproc.morphologyEx(binary, binary, Imgproc.MORPH_OPEN, openKernel)
                    hierarchy = Mat()
                    Imgproc.findContours(
                        binary,
                        contours,
                        hierarchy,
                        Imgproc.RETR_EXTERNAL,
                        Imgproc.CHAIN_APPROX_SIMPLE,
                    )
                    val largest = contours.maxByOrNull { Imgproc.contourArea(it) }
                        ?: return EdgeSegmentResult(null, (System.nanoTime() - startNs) / 1_000_000L, detail = "没有分割前景轮廓")
                    val quad = findQuad(largest, workW, workH)
                        ?: return EdgeSegmentResult(null, (System.nanoTime() - startNs) / 1_000_000L, detail = "分割轮廓无法近似为可靠四边形")
                    val durationMs = (System.nanoTime() - startNs) / 1_000_000L
                    return EdgeSegmentResult(
                        corners = quad,
                        durationMs = durationMs,
                        strategy = "ai-u2netp",
                    )
                } finally {
                    contours.forEach { it.release() }
                    hierarchy?.release()
                    openKernel?.release()
                    closeKernel?.release()
                    binary.release()
                }
            } catch (t: Throwable) {
                if (t is OutOfMemoryError) {
                    diagnostics.error("AIEdge", "AI 找边内存不足，后续帧回退 OpenCV", t)
                } else {
                    diagnostics.error("AIEdge", "AI 找边失败，后续帧回退 OpenCV：${t.message ?: t.javaClass.simpleName}", t)
                }
                disabled = true
                return EdgeSegmentResult(null, (System.nanoTime() - startNs) / 1_000_000L, detail = "AI 推理失败")
            } finally {
                workMask?.release()
                mask?.release()
                resized?.release()
                rgb?.release()
                rgba?.release()
            }
        }
    }

    private fun ensureInitializedLocked(): Boolean {
        if (ready) return true
        return try {
            OnnxRuntimeRuntime.requireReady()
            val env = OnnxRuntimeRuntime.environment()
            val modelFile = modelStore.ensure(BundledModels.EdgeSegmenter)
            val options = OrtSession.SessionOptions()
            try {
                options.setIntraOpNumThreads(2)
                options.setInterOpNumThreads(1)
                options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                session = env.createSession(modelFile.absolutePath, options)
            } finally {
                options.close()
            }
            val created = session ?: throw IOException("AI 找边模型创建失败")
            inputName = created.inputInfo.keys.firstOrNull()
                ?: throw IOException("AI 找边模型没有输入")
            ready = true
            diagnostics.info(
                "AIEdge",
                "AI 找边模型加载完成：${modelFile.name}，${modelFile.length()} 字节，" +
                    "输入 320×320 RGB，输出显著性图；ONNX Runtime v${OnnxRuntimeRuntime.requireReady().version}",
            )
            true
        } catch (t: Throwable) {
            runCatching { session?.close() }
            session = null
            ready = false
            disabled = true
            diagnostics.error("AIEdge", "AI 找边模型加载失败，自动退回阶段 2.5 的 OpenCV 找边", t)
            false
        }
    }

    private fun nchwInput(rgb: Mat): FloatArray {
        val size = U2NET_INPUT * U2NET_INPUT
        val bytes = ByteArray(size * 3)
        rgb.get(0, 0, bytes)
        val output = FloatArray(size * 3)
        for (i in 0 until size) {
            val offset = i * 3
            output[i] = ((bytes[offset].toInt() and 0xFF) / 255f - MEAN[0]) / STD[0]
            output[size + i] = ((bytes[offset + 1].toInt() and 0xFF) / 255f - MEAN[1]) / STD[1]
            output[size * 2 + i] = ((bytes[offset + 2].toInt() and 0xFF) / 255f - MEAN[2]) / STD[2]
        }
        return output
    }

    private fun runSession(
        env: OrtEnvironment,
        currentSession: OrtSession,
        input: FloatArray,
    ): ModelOutput {
        var tensor: OnnxTensor? = null
        var result: OrtSession.Result? = null
        try {
            tensor = OnnxTensor.createTensor(
                env,
                FloatBuffer.wrap(input),
                longArrayOf(1, 3, U2NET_INPUT.toLong(), U2NET_INPUT.toLong()),
            )
            result = currentSession.run(mapOf(inputName to tensor))
            val output = result.get(0) as? OnnxTensor
                ?: throw IOException("U2-Netp 输出不是张量")
            val info = output.info as? TensorInfo
                ?: throw IOException("U2-Netp 输出缺少 TensorInfo")
            val shape = info.shape
            var count = 1L
            for (dim in shape) count *= dim
            if (count <= 0L || count > Int.MAX_VALUE) throw IOException("U2-Netp 输出尺寸异常：${shape.contentToString()}")
            val values = FloatArray(count.toInt())
            val buffer = output.floatBuffer
            buffer.rewind()
            buffer.get(values)
            return ModelOutput(shape, values)
        } finally {
            runCatching { result?.close() }
            runCatching { tensor?.close() }
        }
    }

    private fun findQuad(contour: MatOfPoint, width: Int, height: Int): List<NormalizedPoint>? {
        val contourPoints = contour.toArray()
        if (contourPoints.size < 3) return null
        val hullIndices = MatOfInt()
        var hullCurve: MatOfPoint2f? = null
        try {
            Imgproc.convexHull(contour, hullIndices)
            val hullPoints = hullIndices.toArray().toList()
                .mapNotNull { index -> contourPoints.getOrNull(index) }
            if (hullPoints.size < 4) return null
            val curve = MatOfPoint2f(*hullPoints.toTypedArray())
            hullCurve = curve
            val perimeter = Imgproc.arcLength(curve, true)
            if (perimeter <= 0.0) return null
            for (epsilon in EPSILONS) {
                val approx = MatOfPoint2f()
                try {
                    Imgproc.approxPolyDP(curve, approx, epsilon * perimeter, true)
                    val vertexCount = approx.total().toInt()
                    if (vertexCount < 4) continue
                    val normalized = when {
                        vertexCount == 4 -> approx.toArray().map { point ->
                            NormalizedPoint((point.x / width).toFloat(), (point.y / height).toFloat())
                        }

                        vertexCount in 5..12 -> DocumentGeometry.simplifyPolygonToQuad(
                            approx.toArray().map { point ->
                                NormalizedPoint((point.x / width).toFloat(), (point.y / height).toFloat())
                            },
                            minArea = 0f,
                        )

                        else -> null
                    } ?: continue
                    val ordered = DocumentGeometry.orderCorners(normalized)
                    if (!DocumentGeometry.isValidQuad(ordered, MIN_AREA_RATIO)) continue
                    if (!DocumentGeometry.isReasonableAspect(
                            ordered,
                            width,
                            height,
                            maxRatio = MAX_ASPECT_RATIO,
                        )
                    ) {
                        continue
                    }
                    return ordered
                } finally {
                    approx.release()
                }
            }
        } finally {
            hullCurve?.release()
            hullIndices.release()
        }
        return null
    }

    private data class ModelOutput(
        val shape: LongArray,
        val data: FloatArray,
    )

    private companion object {
        const val U2NET_INPUT = 320
        const val WORK_LONG_EDGE = 960
        const val MASK_THRESHOLD = 0.5f
        const val MIN_AREA_RATIO = 0.08f
        const val MAX_ASPECT_RATIO = 4.0f
        val EPSILONS = doubleArrayOf(0.01, 0.015, 0.022, 0.03, 0.04, 0.055, 0.075, 0.1)
        val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
        val STD = floatArrayOf(0.229f, 0.224f, 0.225f)
    }
}
