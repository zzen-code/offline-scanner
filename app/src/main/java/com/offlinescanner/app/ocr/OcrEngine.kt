package com.offlinescanner.app.ocr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.offlinescanner.app.cv.DocumentGeometry
import com.offlinescanner.app.cv.ImageSampling
import com.offlinescanner.app.data.NormalizedPoint
import com.offlinescanner.app.debug.DiagnosticsLog
import com.offlinescanner.app.inference.AssetModelStore
import com.offlinescanner.app.inference.BundledModels
import com.offlinescanner.app.inference.OnnxRuntimeRuntime
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.RotatedRect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.io.File
import java.io.IOException
import java.nio.FloatBuffer
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private data class ModelOutput(
    val shape: LongArray,
    val data: FloatArray,
)

private data class TextCandidate(
    val points: List<NormalizedPoint>,
    val score: Float,
)

/**
 * 端侧 PP-OCRv4 中文印刷体识别引擎（ONNX Runtime + OpenCV 预处理/透视裁切）。
 *
 * 管线：
 * 1. DBNet 检测模型输出概率图 -> 阈值/轮廓/minAreaRect/box score/unclip -> 归一化文本行四边形；
 * 2. 按四边形透视裁出单行 -> 高 48px、宽度动态对齐 PP-OCR rec 输入；
 * 3. CTC 贪心解码 -> 置信度、阅读顺序排序；
 * 4. 返回带归一化坐标的结果，由仓库持久化 txt/json。
 *
 * 所有模型都来自 APK 内的真实 ONNX 权重，SHA-256 由 [BundledModels] 在首次解包时校验。
 * 任一步失败都抛出异常，不返回空壳伪造结果。
 */
class OcrEngine(
    context: Context,
    private val diagnostics: DiagnosticsLog,
) {
    private val appContext = context.applicationContext
    private val modelStore = AssetModelStore(appContext, diagnostics)
    private val lock = Any()

    private var ready = false
    private var detSession: OrtSession? = null
    private var recSession: OrtSession? = null
    private var detInputName = ""
    private var recInputName = ""
    private var alphabet: List<String> = emptyList()
    private var recClasses = 0
    private var loadDurationMs = 0L

    /**
     * 识别页面文件。调用方提供真实图片文件；内部按长边 2400 采样（坐标始终归一化，
     * 不影响 PDF 映射），并返回对应当前文件名的 OCR 结果。
     */
    fun recognizeFile(file: File): OcrPageResult {
        if (!file.isFile || file.length() == 0L) throw IOException("OCR 输入图片缺失或为空：${file.name}")
        val bitmap = try {
            ImageSampling.decodeSampledBitmap(
                file = file,
                maxDimension = OCR_INPUT_LONG_EDGE,
                preferLowMemory = false,
            )
        } catch (oom: OutOfMemoryError) {
            throw IOException("OCR 图片过大，内存不足", oom)
        } ?: throw IOException("OCR 输入图片无法解码：${file.name}")
        try {
            val dimensions = readImageBounds(file).let {
                if (it.first > 0 && it.second > 0) it else bitmap.width to bitmap.height
            }
            val result = recognizeBitmap(bitmap, file.name)
            return result.copy(
                sourceWidth = dimensions.first,
                sourceHeight = dimensions.second,
            )
        } finally {
            bitmap.recycle()
        }
    }

    private fun recognizeBitmap(bitmap: Bitmap, sourceFileName: String): OcrPageResult {
        synchronized(lock) {
            ensureInitializedLocked()
            val env = OnnxRuntimeRuntime.environment()
            val startNs = System.nanoTime()

            val rgba = Mat()
            var bgr: Mat? = null
            try {
                Utils.bitmapToMat(bitmap, rgba)
                val bgrMat = Mat()
                bgr = bgrMat
                Imgproc.cvtColor(rgba, bgrMat, Imgproc.COLOR_RGBA2BGR)
                // 只保留 BGR；释放 RGBA 可少占一整张页面图的内存。
                rgba.release()

                val detStartNs = System.nanoTime()
                val candidates = detectTextCandidatesLocked(env, bgrMat)
                val detMs = (System.nanoTime() - detStartNs) / 1_000_000L

                val recStartNs = System.nanoTime()
                val recognized = ArrayList<OcrLine>(candidates.size)
                for (candidate in candidates) {
                    val line = recognizeCandidateLocked(env, bgrMat, candidate)
                    if (line != null && line.text.isNotBlank() && line.confidence >= MIN_RECOGNITION_CONFIDENCE) {
                        recognized += line
                    }
                }
                val recMs = (System.nanoTime() - recStartNs) / 1_000_000L

                val sorted = OcrReadingOrder.sort(recognized)
                val fullText = sorted.joinToString("\n") { it.text }
                val averageConfidence = if (sorted.isEmpty()) 0.0 else sorted.sumOf { it.confidence.toDouble() } / sorted.size
                val totalMs = (System.nanoTime() - startNs) / 1_000_000L
                diagnostics.info(
                    "OCR",
                    "OCR 完成：$sourceFileName，检测候选 ${candidates.size} 框，识别 ${sorted.size} 行，" +
                        "平均置信度 ${(averageConfidence * 100.0).roundToInt()}%，检测 ${detMs} ms，" +
                        "识别 ${recMs} ms，合计 ${totalMs} ms",
                )
                return OcrPageResult(
                    sourceFile = sourceFileName,
                    sourceWidth = bitmap.width,
                    sourceHeight = bitmap.height,
                    recognizedAt = System.currentTimeMillis(),
                    lines = sorted,
                    fullText = fullText,
                )
            } catch (t: Throwable) {
                if (t is IOException) throw t
                throw IOException("OCR 识别失败：${t.message ?: t.javaClass.simpleName}", t)
            } finally {
                bgr?.release()
                rgba.release()
            }
        }
    }

    private fun ensureInitializedLocked() {
        if (ready) return
        val startNs = System.nanoTime()
        var newDet: OrtSession? = null
        var newRec: OrtSession? = null
        try {
            OnnxRuntimeRuntime.requireReady()
            val env = OnnxRuntimeRuntime.environment()
            val detFile = modelStore.ensure(BundledModels.OcrDet)
            val recFile = modelStore.ensure(BundledModels.OcrRec)
            val dictFile = modelStore.ensure(BundledModels.OcrDict)

            val dictionary = dictFile.readLines(Charsets.UTF_8)
            if (dictionary.isEmpty()) throw IOException("OCR 字典为空")
            val combinedAlphabet = ArrayList<String>(dictionary.size + 2)
            combinedAlphabet += ""
            combinedAlphabet += dictionary
            combinedAlphabet += " "
            alphabet = combinedAlphabet

            val options = OrtSession.SessionOptions()
            try {
                options.setIntraOpNumThreads(2)
                options.setInterOpNumThreads(1)
                options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                newDet = env.createSession(detFile.absolutePath, options)
                newRec = env.createSession(recFile.absolutePath, options)
            } finally {
                options.close()
            }
            val detIn = newDet!!.inputInfo.keys.firstOrNull()
                ?: throw IOException("OCR 检测模型没有输入")
            val recIn = newRec!!.inputInfo.keys.firstOrNull()
                ?: throw IOException("OCR 识别模型没有输入")
            detSession = newDet
            recSession = newRec
            detInputName = detIn
            recInputName = recIn
            recClasses = alphabet.size
            loadDurationMs = (System.nanoTime() - startNs) / 1_000_000L
            ready = true
            diagnostics.info(
                "OCR",
                "OCR 模型加载完成：det=${detFile.name}（${detFile.length()} B），" +
                    "rec=${recFile.name}（${recFile.length()} B），字典 ${alphabet.size - 2} 字，" +
                    "输出类别 $recClasses，加载耗时 $loadDurationMs ms",
            )
        } catch (t: Throwable) {
            runCatching { newDet?.close() }
            runCatching { newRec?.close() }
            detSession = null
            recSession = null
            ready = false
            if (t is IOException) throw t
            throw IOException("OCR 模型加载失败：${t.message ?: t.javaClass.simpleName}", t)
        }
    }

    /**
     * DBNet 后处理。与 RapidOCR/PaddleOCR 的核心顺序一致：
     * 概率图阈值 -> 2×2 膨胀 -> 轮廓 minAreaRect -> 框内平均分 -> unclip 扩张。
     * pyclipper 不参与 Android 构建，这里用旋转矩形四边等距扩张近似 unclip。
     */
    private fun detectTextCandidatesLocked(env: OrtEnvironment, bgr: Mat): List<TextCandidate> {
        val sourceW = bgr.cols()
        val sourceH = bgr.rows()
        if (sourceW < 8 || sourceH < 8) return emptyList()

        val scale = detectionScale(sourceW, sourceH)
        val targetW = max(32, ((sourceW * scale / 32.0).roundToInt() * 32))
        val targetH = max(32, ((sourceH * scale / 32.0).roundToInt() * 32))
        val resized = Mat()
        var normalized: Mat? = null
        var prob: Mat? = null
        var mask: Mat? = null
        var dilateKernel: Mat? = null
        try {
            Imgproc.resize(
                bgr,
                resized,
                Size(targetW.toDouble(), targetH.toDouble()),
                0.0,
                0.0,
                if (scale < 1.0) Imgproc.INTER_AREA else Imgproc.INTER_LINEAR,
            )
            val floatMat = Mat()
            normalized = floatMat
            resized.convertTo(floatMat, CvType.CV_32FC3, 1.0 / 127.5, -1.0)
            val input = nchwFromFloatMat(floatMat)
            val output = runSessionFloat(
                session = detSession ?: throw IOException("OCR 检测模型尚未加载"),
                inputName = detInputName,
                input = input,
                shape = longArrayOf(1, 3, targetH.toLong(), targetW.toLong()),
            )
            if (output.shape.size != 4 || output.shape[1] != 1L) {
                throw IOException("OCR 检测模型输出形状异常：${output.shape.contentToString()}")
            }
            val outH = output.shape[2].toInt()
            val outW = output.shape[3].toInt()
            if (outH <= 0 || outW <= 0 || output.data.size < outH * outW) {
                throw IOException("OCR 检测模型输出为空")
            }

            val scores = if (output.data.size == outH * outW) {
                output.data
            } else {
                output.data.copyOf(outH * outW)
            }
            val probability = Mat(outH, outW, CvType.CV_32FC1)
            prob = probability
            probability.put(0, 0, scores)

            val binary = Mat(outH, outW, CvType.CV_8UC1)
            mask = binary
            val pixels = ByteArray(outH * outW)
            for (i in 0 until outH * outW) {
                pixels[i] = if (scores[i] >= DET_THRESHOLD) 255.toByte() else 0
            }
            binary.put(0, 0, pixels)

            // RapidOCR PP-OCRv4 默认 use_dilation=true：2×2 膨胀可连接相邻笔画。
            dilateKernel = Mat.ones(2, 2, CvType.CV_8UC1)
            Imgproc.dilate(binary, binary, dilateKernel)

            val contours = ArrayList<MatOfPoint>()
            val hierarchy = Mat()
            try {
                Imgproc.findContours(
                    binary,
                    contours,
                    hierarchy,
                    Imgproc.RETR_LIST,
                    Imgproc.CHAIN_APPROX_SIMPLE,
                )
                val candidates = ArrayList<TextCandidate>()
                val ordered = contours.sortedByDescending { Imgproc.contourArea(it) }
                for (contour in ordered) {
                    if (candidates.size >= MAX_TEXT_CANDIDATES) break
                    if (Imgproc.contourArea(contour) < 4.0) continue
                    val contourPoints = contour.toArray()
                    if (contourPoints.size < 4) continue
                    val contour2f = MatOfPoint2f(*contourPoints)
                    val rect = try {
                        Imgproc.minAreaRect(contour2f)
                    } finally {
                        contour2f.release()
                    }
                    val minSide = min(rect.size.width, rect.size.height)
                    if (minSide < DET_MIN_SIZE) continue
                    val points = rectPoints(rect)
                    val score = boxScore(probability, points)
                    if (score < DET_BOX_THRESHOLD) continue

                    val area = polygonArea(points)
                    val perimeter = polygonPerimeter(points)
                    if (area <= 0.0 || perimeter <= 0.0) continue
                    val distance = area * DET_UNCLIP_RATIO / perimeter
                    val expanded = RotatedRect(
                        rect.center,
                        Size(rect.size.width + 2.0 * distance, rect.size.height + 2.0 * distance),
                        rect.angle,
                    )
                    if (min(expanded.size.width, expanded.size.height) < DET_MIN_SIZE + 2.0) continue
                    val expandedPoints = rectPoints(expanded)
                    val normalizedPoints = expandedPoints.map { point ->
                        NormalizedPoint(
                            x = (point.x / outW).toFloat().coerceIn(0f, 1f),
                            y = (point.y / outH).toFloat().coerceIn(0f, 1f),
                        )
                    }
                    val orderedQuad = DocumentGeometry.orderCorners(normalizedPoints)
                    val boxW = (orderedQuad.maxOf { it.x } - orderedQuad.minOf { it.x }) * sourceW
                    val boxH = (orderedQuad.maxOf { it.y } - orderedQuad.minOf { it.y }) * sourceH
                    if (boxW < 4f || boxH < 4f) continue
                    candidates += TextCandidate(orderedQuad, score)
                }
                return candidates
            } finally {
                hierarchy.release()
                contours.forEach { it.release() }
            }
        } finally {
            dilateKernel?.release()
            mask?.release()
            prob?.release()
            normalized?.release()
            resized.release()
        }
    }

    private fun recognizeCandidateLocked(
        env: OrtEnvironment,
        bgr: Mat,
        candidate: TextCandidate,
    ): OcrLine? {
        val sourceW = bgr.cols()
        val sourceH = bgr.rows()
        val points = candidate.points.map { point ->
            Point((point.x * sourceW).toDouble(), (point.y * sourceH).toDouble())
        }
        val topWidth = distance(points[0], points[1])
        val bottomWidth = distance(points[3], points[2])
        val leftHeight = distance(points[0], points[3])
        val rightHeight = distance(points[1], points[2])
        val cropW = max(topWidth, bottomWidth).roundToInt().coerceAtLeast(1)
        val cropH = max(leftHeight, rightHeight).roundToInt().coerceAtLeast(1)
        if (cropW < 2 || cropH < 2) return null

        val srcPoints = MatOfPoint2f(*points.toTypedArray())
        val dstPoints = MatOfPoint2f(
            Point(0.0, 0.0),
            Point((cropW - 1).toDouble(), 0.0),
            Point((cropW - 1).toDouble(), (cropH - 1).toDouble()),
            Point(0.0, (cropH - 1).toDouble()),
        )
        var transform: Mat? = null
        val crop = Mat()
        var oriented: Mat? = null
        var resized: Mat? = null
        var normalized: Mat? = null
        try {
            transform = Imgproc.getPerspectiveTransform(srcPoints, dstPoints)
            Imgproc.warpPerspective(
                bgr,
                crop,
                transform,
                Size(cropW.toDouble(), cropH.toDouble()),
                Imgproc.INTER_CUBIC,
                Core.BORDER_REPLICATE,
            )
            var recognitionSource = crop
            if (crop.rows().toFloat() / crop.cols().coerceAtLeast(1) >= 1.5f) {
                val rotated = Mat()
                oriented = rotated
                Core.rotate(crop, rotated, Core.ROTATE_90_COUNTERCLOCKWISE)
                recognitionSource = rotated
            }

            val aspect = recognitionSource.cols().toFloat() / recognitionSource.rows().coerceAtLeast(1)
            val naturalWidth = ceil(REC_HEIGHT * aspect).toInt().coerceAtLeast(1)
            val resizedWidth = min(naturalWidth, REC_MAX_WIDTH).coerceAtLeast(1)
            val inputWidth = max(REC_MIN_WIDTH, resizedWidth)
            val target = Mat()
            resized = target
            Imgproc.resize(
                recognitionSource,
                target,
                Size(resizedWidth.toDouble(), REC_HEIGHT.toDouble()),
                0.0,
                0.0,
                Imgproc.INTER_LINEAR,
            )
            val floatMat = Mat()
            normalized = floatMat
            target.convertTo(floatMat, CvType.CV_32FC3, 1.0 / 127.5, -1.0)
            val interleaved = FloatArray(REC_HEIGHT * resizedWidth * 3)
            floatMat.get(0, 0, interleaved)
            val planeSize = REC_HEIGHT * inputWidth
            val input = FloatArray(planeSize * 3)
            for (row in 0 until REC_HEIGHT) {
                for (col in 0 until resizedWidth) {
                    val src = (row * resizedWidth + col) * 3
                    val dst = row * inputWidth + col
                    input[dst] = interleaved[src]
                    input[planeSize + dst] = interleaved[src + 1]
                    input[planeSize * 2 + dst] = interleaved[src + 2]
                }
            }

            val session = recSession ?: throw IOException("OCR 识别模型尚未加载")
            var tensor: OnnxTensor? = null
            var result: OrtSession.Result? = null
            try {
                tensor = OnnxTensor.createTensor(
                    env,
                    FloatBuffer.wrap(input),
                    longArrayOf(1, 3, REC_HEIGHT.toLong(), inputWidth.toLong()),
                )
                result = session.run(mapOf(recInputName to tensor))
                val output = result.get(0) as? OnnxTensor
                    ?: throw IOException("OCR 识别模型输出不是张量")
                val shape = (output.info as TensorInfo).shape
                if (shape.size != 3) throw IOException("OCR 识别模型输出形状异常：${shape.contentToString()}")
                val steps = shape[1].toInt()
                val classes = shape[2].toInt()
                if (steps <= 0 || classes != recClasses) {
                    throw IOException("OCR 识别模型类别数不匹配：模型 $classes，字典 $recClasses")
                }
                val buffer = output.floatBuffer
                buffer.rewind()
                val decoded = CtcDecoder.decode(buffer, steps, classes, alphabet)
                if (decoded.text.isBlank()) return null
                val box = OcrBox.fromPoints(candidate.points)
                return OcrLine(
                    text = decoded.text,
                    confidence = decoded.confidence,
                    box = box,
                    points = candidate.points,
                )
            } finally {
                runCatching { result?.close() }
                runCatching { tensor?.close() }
            }
        } finally {
            normalized?.release()
            resized?.release()
            oriented?.release()
            crop.release()
            transform?.release()
            srcPoints.release()
            dstPoints.release()
        }
    }

    private fun runSessionFloat(
        session: OrtSession,
        inputName: String,
        input: FloatArray,
        shape: LongArray,
    ): ModelOutput {
        val env = OnnxRuntimeRuntime.environment()
        var tensor: OnnxTensor? = null
        var result: OrtSession.Result? = null
        try {
            tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(input), shape)
            result = session.run(mapOf(inputName to tensor))
            val output = result.get(0) as? OnnxTensor
                ?: throw IOException("ONNX 模型输出不是张量")
            val info = output.info as? TensorInfo
                ?: throw IOException("ONNX 模型输出缺少 TensorInfo")
            val outputShape = info.shape
            var count = 1L
            for (dim in outputShape) count *= dim
            if (count <= 0L || count > Int.MAX_VALUE) throw IOException("ONNX 输出尺寸异常：${outputShape.contentToString()}")
            val values = FloatArray(count.toInt())
            val buffer = output.floatBuffer
            buffer.rewind()
            buffer.get(values)
            return ModelOutput(outputShape, values)
        } finally {
            runCatching { result?.close() }
            runCatching { tensor?.close() }
        }
    }

    private fun nchwFromFloatMat(floatMat: Mat): FloatArray {
        val rows = floatMat.rows()
        val cols = floatMat.cols()
        val plane = rows * cols
        val output = FloatArray(plane * 3)
        val rowBuffer = FloatArray(cols * 3)
        for (row in 0 until rows) {
            floatMat.get(row, 0, rowBuffer)
            val base = row * cols
            for (col in 0 until cols) {
                val i = col * 3
                output[base + col] = rowBuffer[i]
                output[plane + base + col] = rowBuffer[i + 1]
                output[plane * 2 + base + col] = rowBuffer[i + 2]
            }
        }
        return output
    }

    private fun detectionScale(width: Int, height: Int): Double {
        val maxSide = max(width, height)
        val minSide = min(width, height)
        var scale = 1.0
        if (maxSide > DET_LIMIT_MAX) scale = DET_LIMIT_MAX.toDouble() / maxSide
        if (minSide * scale < DET_LIMIT_MIN) scale = DET_LIMIT_MIN.toDouble() / minSide
        if (maxSide * scale > DET_LIMIT_MAX) scale = DET_LIMIT_MAX.toDouble() / maxSide
        return scale
    }

    private fun rectPoints(rect: RotatedRect): Array<Point> =
        Array(4) { Point() }.also { rect.points(it) }

    /** 旋转矩形内概率均值，等价于 PaddleOCR DBPostProcess.box_score_fast 的近似实现。 */
    private fun boxScore(probability: Mat, points: Array<Point>): Float {
        val h = probability.rows()
        val w = probability.cols()
        if (h <= 0 || w <= 0) return 0f
        val xmin = floor(points.minOf { it.x }).toInt().coerceIn(0, w - 1)
        val xmax = ceil(points.maxOf { it.x }).toInt().coerceIn(0, w - 1)
        val ymin = floor(points.minOf { it.y }).toInt().coerceIn(0, h - 1)
        val ymax = ceil(points.maxOf { it.y }).toInt().coerceIn(0, h - 1)
        val roiW = xmax - xmin + 1
        val roiH = ymax - ymin + 1
        if (roiW <= 0 || roiH <= 0) return 0f

        val local = MatOfPoint(*points.map { Point(it.x - xmin, it.y - ymin) }.toTypedArray())
        val mask = Mat.zeros(roiH, roiW, CvType.CV_8UC1)
        val roi = probability.submat(ymin, ymax + 1, xmin, xmax + 1)
        return try {
            Imgproc.fillPoly(mask, listOf(local), Scalar(255.0))
            Core.mean(roi, mask).`val`[0].toFloat().coerceIn(0f, 1f)
        } finally {
            roi.release()
            mask.release()
            local.release()
        }
    }

    private fun polygonArea(points: Array<Point>): Double {
        var sum = 0.0
        for (i in points.indices) {
            val a = points[i]
            val b = points[(i + 1) % points.size]
            sum += a.x * b.y - b.x * a.y
        }
        return kotlin.math.abs(sum) / 2.0
    }

    private fun polygonPerimeter(points: Array<Point>): Double {
        var total = 0.0
        for (i in points.indices) {
            total += distance(points[i], points[(i + 1) % points.size])
        }
        return total
    }

    private fun distance(a: Point, b: Point): Double = hypot(a.x - b.x, a.y - b.y)

    private fun readImageBounds(file: File): Pair<Int, Int> {
        return try {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, options)
            options.outWidth to options.outHeight
        } catch (_: Throwable) {
            0 to 0
        }
    }

    private companion object {
        const val OCR_INPUT_LONG_EDGE = 2400
        const val DET_LIMIT_MAX = 1600
        const val DET_LIMIT_MIN = 736
        const val DET_THRESHOLD = 0.3f
        const val DET_BOX_THRESHOLD = 0.5f
        const val DET_UNCLIP_RATIO = 1.6
        const val DET_MIN_SIZE = 3.0
        const val MAX_TEXT_CANDIDATES = 500
        const val REC_HEIGHT = 48
        const val REC_MIN_WIDTH = 320
        const val REC_MAX_WIDTH = 1280
        const val MIN_RECOGNITION_CONFIDENCE = 0.5f
    }
}
