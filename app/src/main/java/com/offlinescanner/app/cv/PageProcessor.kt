package com.offlinescanner.app.cv

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.offlinescanner.app.data.FilterType
import com.offlinescanner.app.data.NormalizedPoint
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class ProcessedImageInfo(
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val fileBytes: Long,
)

data class PagePreviewResult(
    val bitmap: Bitmap,
    val width: Int,
    val height: Int,
    val durationMs: Long,
)

/**
 * 阶段二页面处理管线：
 * 全分辨率原图 -> 四角透视拉平 -> 原图/增亮增强/黑白文档 -> JPEG 成品图。
 *
 * OpenCV 的 Mat 全部在 finally 中 release；预览只使用采样图，保存成品始终从全分辨率原图出发。
 */
object PageProcessor {

    const val PROCESSED_JPEG_QUALITY = 95
    const val PREVIEW_LONG_EDGE = 1600
    private const val DETECTION_SAMPLE_DIMENSION = 2000
    private const val MAX_PREVIEW_INPUT_DIMENSION = 2400

    /** 成品/预览去阴影归一化目标与阴影像素最大增益；限制暗部噪声放大倍数。 */
    private const val NORMALIZE_TARGET = 248.0
    private const val MAX_SHADOW_GAIN = 4.5
    private const val LEVELS_LOW_PERCENTILE = 0.02
    private const val LEVELS_HIGH_PERCENTILE = 0.85

    /**
     * 裁剪页专用自动找边：先解码约 2000px 的高质量采样图，再用长边 1280px 工作图检测，
     * 比相机实时预览的 960px 更利于识别较小的纸面轮廓。
     */
    fun detectRawCorners(
        rawFile: File,
        maxDetectionDimension: Int = 1280,
        segmenter: EdgeSegmenter? = null,
    ): DetectionResult? {
        if (!rawFile.isFile) return null
        val sample = ImageSampling.decodeSampledBitmap(
            file = rawFile,
            maxDimension = DETECTION_SAMPLE_DIMENSION,
            preferLowMemory = false,
        ) ?: return null
        try {
            return DocumentDetector.detect(sample, maxWorkingDimension = maxDetectionDimension, segmenter = segmenter)
        } finally {
            sample.recycle()
        }
    }

    /** 用于裁剪页滤镜预览；默认长边 1600px，避免预览压缩过低让用户误判成片清晰度。 */
    fun renderPreview(
        rawFile: File,
        corners: List<NormalizedPoint>,
        filter: FilterType,
        maxDimension: Int = PREVIEW_LONG_EDGE,
    ): PagePreviewResult? {
        if (!DocumentGeometry.isValidQuad(corners)) return null
        val startNs = System.nanoTime()
        val sampled = ImageSampling.decodeSampledBitmap(
            file = rawFile,
            maxDimension = MAX_PREVIEW_INPUT_DIMENSION,
            preferLowMemory = false,
        ) ?: return null
        try {
            val processed = processBitmap(sampled, corners, filter, maxDimension) ?: return null
            return PagePreviewResult(
                bitmap = processed,
                width = processed.width,
                height = processed.height,
                durationMs = (System.nanoTime() - startNs) / 1_000_000L,
            )
        } finally {
            sampled.recycle()
        }
    }

    /** 全分辨率成品输出，先写 .part，fsync 后原子替换目标 JPEG。 */
    fun renderToJpeg(
        rawFile: File,
        outputFile: File,
        corners: List<NormalizedPoint>,
        filter: FilterType,
        jpegQuality: Int = PROCESSED_JPEG_QUALITY,
    ): ProcessedImageInfo {
        val startNs = System.nanoTime()
        if (!rawFile.isFile || rawFile.length() == 0L) throw IOException("原始图片不存在或为空")
        if (!DocumentGeometry.isValidQuad(corners)) throw IOException("裁剪角点无效，请调整四角")

        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inScaled = false
        }
        val source = try {
            BitmapFactory.decodeFile(rawFile.absolutePath, options)
        } catch (oom: OutOfMemoryError) {
            throw IOException("原始图片过大，内存不足，无法生成成品图", oom)
        } ?: throw IOException("原始图片解码失败")

        val outputDir = outputFile.parentFile ?: throw IOException("成品图输出目录无效")
        if (!outputDir.exists() && !outputDir.mkdirs()) throw IOException("无法创建成品图输出目录")
        val part = File(outputDir, outputFile.name + ".part")
        part.delete()

        var resultBitmap: Bitmap? = null
        try {
            resultBitmap = try {
                processBitmap(source, corners, filter, DocumentGeometry.DEFAULT_MAX_LONG_EDGE)
            } catch (oom: OutOfMemoryError) {
                throw IOException("图片过大，内存不足，无法完成透视矫正与滤镜处理", oom)
            } ?: throw IOException("裁剪区域无效")
            val width = resultBitmap.width
            val height = resultBitmap.height

            FileOutputStream(part).use { out ->
                if (!resultBitmap.compress(
                        Bitmap.CompressFormat.JPEG,
                        jpegQuality.coerceIn(1, 100),
                        out,
                    )
                ) {
                    throw IOException("成品图 JPEG 编码失败")
                }
                out.flush()
                out.fd.sync()
            }
            moveAtomically(part, outputFile)
            return ProcessedImageInfo(
                width = width,
                height = height,
                durationMs = (System.nanoTime() - startNs) / 1_000_000L,
                fileBytes = outputFile.length(),
            )
        } catch (t: Throwable) {
            part.delete()
            if (t is IOException) throw t
            if (t is OutOfMemoryError) throw IOException("内存不足，无法生成成品图", t)
            throw IOException(t.message ?: "生成成品图失败", t)
        } finally {
            resultBitmap?.recycle()
            source.recycle()
        }
    }

    /** 返回新建的 Bitmap；输入 bitmap 由调用方负责 recycle。 */
    private fun processBitmap(
        bitmap: Bitmap,
        corners: List<NormalizedPoint>,
        filter: FilterType,
        maxLongEdge: Int,
    ): Bitmap? {
        val target = DocumentGeometry.targetSize(
            corners = corners,
            sourceWidth = bitmap.width,
            sourceHeight = bitmap.height,
            maxLongEdge = maxLongEdge,
        ) ?: return null

        var current: Mat? = null
        val sourceRgba = Mat()
        try {
            Utils.bitmapToMat(bitmap, sourceRgba)
            val sourceBgr = Mat()
            try {
                Imgproc.cvtColor(sourceRgba, sourceBgr, Imgproc.COLOR_RGBA2BGR)
                current = warpToRect(sourceBgr, corners, target.width, target.height)
            } finally {
                sourceBgr.release()
            }

            when (filter) {
                FilterType.ORIGINAL -> Unit
                FilterType.ENHANCE -> {
                    val enhanced = applyEnhance(current!!)
                    current.release()
                    current = enhanced
                }

                FilterType.BLACK_WHITE -> {
                    val monochrome = applyBlackWhite(current!!)
                    current.release()
                    current = monochrome
                }
            }

            val outputRgba = Mat()
            var outputBitmap: Bitmap? = null
            try {
                Imgproc.cvtColor(current, outputRgba, Imgproc.COLOR_BGR2RGBA)
                outputBitmap = Bitmap.createBitmap(target.width, target.height, Bitmap.Config.ARGB_8888)
                Utils.matToBitmap(outputRgba, outputBitmap)
                return outputBitmap
            } catch (t: Throwable) {
                outputBitmap?.recycle()
                throw t
            } finally {
                outputRgba.release()
            }
        } finally {
            sourceRgba.release()
            current?.release()
        }
    }

    private fun warpToRect(
        sourceBgr: Mat,
        corners: List<NormalizedPoint>,
        targetWidth: Int,
        targetHeight: Int,
    ): Mat {
        val points = corners.map { DocumentGeometry.normalizedToPixel(it, sourceBgr.cols(), sourceBgr.rows()) }
        val srcPoints = MatOfPoint2f(
            Point(points[0].x.toDouble(), points[0].y.toDouble()),
            Point(points[1].x.toDouble(), points[1].y.toDouble()),
            Point(points[2].x.toDouble(), points[2].y.toDouble()),
            Point(points[3].x.toDouble(), points[3].y.toDouble()),
        )
        val dstPoints = MatOfPoint2f(
            Point(0.0, 0.0),
            Point((targetWidth - 1).toDouble(), 0.0),
            Point((targetWidth - 1).toDouble(), (targetHeight - 1).toDouble()),
            Point(0.0, (targetHeight - 1).toDouble()),
        )
        var transform: Mat? = null
        val destination = Mat()
        try {
            transform = Imgproc.getPerspectiveTransform(srcPoints, dstPoints)
            Imgproc.warpPerspective(
                sourceBgr,
                destination,
                transform,
                Size(targetWidth.toDouble(), targetHeight.toDouble()),
                Imgproc.INTER_CUBIC,
                Core.BORDER_REPLICATE,
            )
            return destination
        } catch (t: Throwable) {
            destination.release()
            throw t
        } finally {
            transform?.release()
            srcPoints.release()
            dstPoints.release()
        }
    }

    /**
     * 增亮增强（阶段 2.5 重做）：
     * 1. 小图估计纸面光照背景（闭运算 + 高斯），带最大增益限制的除法归一化去阴影；
     * 2. 只对 LAB 的 L 通道做分位点色阶：纸面高分位推到纯白，文字黑场温和压深；
     * 3. 轻度保边 bilateral 去噪，再对 L 做克制的 USM 锐化；
     * A/B 色度通道保持不变，彩色印章与彩字不会被二值化。
     * 不再使用容易放大白纸底噪的强 CLAHE。
     */
    private fun applyEnhance(sourceBgr: Mat): Mat {
        val lab = Mat()
        val l = Mat()
        val a = Mat()
        val b = Mat()
        var normalizedL: Mat? = null
        var leveledL: Mat? = null
        var denoisedL: Mat? = null
        var blurL: Mat? = null
        val sharpL = Mat()
        val mergedLab = Mat()
        val output = Mat()
        var success = false
        try {
            Imgproc.cvtColor(sourceBgr, lab, Imgproc.COLOR_BGR2Lab)
            Core.split(lab, listOf(l, a, b))
            lab.release()

            val normalized = normalizeLuminanceWithProtection(l)
            normalizedL = normalized
            val leveled = applyPercentileLevels(normalized)
            leveledL = leveled
            val denoised = Mat()
            denoisedL = denoised
            // 轻度保边去噪：d=7、色差阈值 22，抑制归一化后残留纸面噪点；只作用于 L。
            Imgproc.bilateralFilter(leveled, denoised, 7, 22.0, 4.0)
            val blur = Mat()
            blurL = blur
            Imgproc.GaussianBlur(denoised, blur, Size(0.0, 0.0), 0.9)
            // 克制的亮度 USM：1.28 * L - 0.28 * blur(L)，不放大色度噪声。
            Core.addWeighted(denoised, 1.28, blur, -0.28, 0.0, sharpL)

            Core.merge(listOf(sharpL, a, b), mergedLab)
            Imgproc.cvtColor(mergedLab, output, Imgproc.COLOR_Lab2BGR)
            success = true
            return output
        } finally {
            if (!success) output.release()
            lab.release()
            l.release()
            a.release()
            b.release()
            normalizedL?.release()
            leveledL?.release()
            denoisedL?.release()
            blurL?.release()
            sharpL.release()
            mergedLab.release()
        }
    }

    /**
     * 黑白文档（阶段 2.5 重做）：
     * 去阴影归一化 + 分位色阶 → 轻量 bilateral + 3×3 高斯平滑 → 大窗口自适应阈值。
     * 阈值块大小按短边约 1/20～1/15 计算并钳制到 25～75（奇数），C=16，
     * 避免白底黑点和细笔画断裂。
     */
    private fun applyBlackWhite(sourceBgr: Mat): Mat {
        val gray = Mat()
        var normalized: Mat? = null
        var leveled: Mat? = null
        val smoothed = Mat()
        val binary = Mat()
        val output = Mat()
        var success = false
        try {
            Imgproc.cvtColor(sourceBgr, gray, Imgproc.COLOR_BGR2GRAY)
            val norm = normalizeLuminanceWithProtection(gray)
            normalized = norm
            val level = applyPercentileLevels(norm)
            leveled = level

            // 先做一次轻量保边去噪，再 3×3 高斯平滑，尽量消除纸面残留孤立噪点。
            val denoised = Mat()
            try {
                Imgproc.bilateralFilter(level, denoised, 5, 20.0, 3.0)
                Imgproc.GaussianBlur(denoised, smoothed, Size(3.0, 3.0), 0.0)
            } finally {
                denoised.release()
            }
            val minSide = min(smoothed.cols(), smoothed.rows())
            val blockSize = adaptiveBlockSize(minSide)
            Imgproc.adaptiveThreshold(
                smoothed,
                binary,
                255.0,
                Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C,
                Imgproc.THRESH_BINARY,
                blockSize,
                16.0,
            )
            Imgproc.cvtColor(binary, output, Imgproc.COLOR_GRAY2BGR)
            success = true
            return output
        } finally {
            if (!success) output.release()
            gray.release()
            normalized?.release()
            leveled?.release()
            smoothed.release()
            binary.release()
        }
    }

    /**
     * 背景光照估计 + 除法归一化。分母设置下限：
     * 最大增益 = NORMALIZE_TARGET / 分母下限，钳制在 MAX_SHADOW_GAIN 以内，
     * 避免深阴影处噪声被无限放大，之后再靠色阶把纸面推白。
     */
    private fun normalizeLuminanceWithProtection(luminance: Mat): Mat {
        val background = Mat()
        val normalized = Mat()
        try {
            estimateBackground(luminance, background)
            val minDenominator = NORMALIZE_TARGET / MAX_SHADOW_GAIN
            Core.max(background, Scalar(minDenominator), background)
            Core.divide(luminance, background, normalized, NORMALIZE_TARGET)
            return normalized
        } catch (t: Throwable) {
            normalized.release()
            throw t
        } finally {
            background.release()
        }
    }

    /** 只对亮度做分位点 Levels，避免直接拉高全图对比度。 */
    private fun applyPercentileLevels(source: Mat): Mat {
        val (lowPercentile, highPercentile) = computePercentileLevels(source)
        val black = minOf(lowPercentile.toDouble(), 80.0)
        val white = maxOf(highPercentile.toDouble(), black + 50.0).coerceAtMost(252.0)
        val scale = 255.0 / (white - black).coerceAtLeast(1.0)
        val shifted = Mat()
        val mapped = Mat()
        try {
            Core.subtract(source, Scalar(black), shifted)
            Core.multiply(shifted, Scalar(scale), mapped)
            return mapped
        } catch (t: Throwable) {
            mapped.release()
            throw t
        } finally {
            shifted.release()
        }
    }

    private fun computePercentileLevels(luminance: Mat): Pair<Int, Int> {
        val maxSampleSide = 512
        val longest = max(luminance.cols(), luminance.rows()).coerceAtLeast(1)
        val scale = min(1.0, maxSampleSide.toDouble() / longest.toDouble())
        val sampleWidth = (luminance.cols() * scale).roundToInt().coerceAtLeast(1)
        val sampleHeight = (luminance.rows() * scale).roundToInt().coerceAtLeast(1)
        val sample = Mat()
        try {
            if (scale < 1.0) {
                Imgproc.resize(
                    luminance,
                    sample,
                    Size(sampleWidth.toDouble(), sampleHeight.toDouble()),
                    0.0,
                    0.0,
                    Imgproc.INTER_AREA,
                )
            } else {
                luminance.copyTo(sample)
            }
            val histogram = IntArray(256)
            val row = ByteArray(sample.cols())
            for (r in 0 until sample.rows()) {
                sample.get(r, 0, row)
                for (value in row) {
                    histogram[value.toInt() and 0xFF]++
                }
            }
            val total = sample.rows().toLong() * sample.cols().toLong()
            if (total <= 0L) return 20 to 245
            val low = percentileFromHistogram(histogram, total, LEVELS_LOW_PERCENTILE)
            val high = percentileFromHistogram(histogram, total, LEVELS_HIGH_PERCENTILE)
            return low to maxOf(high, low + 1)
        } finally {
            sample.release()
        }
    }

    private fun percentileFromHistogram(histogram: IntArray, total: Long, percentile: Double): Int {
        val target = (total.toDouble() * percentile).toLong().coerceAtLeast(1L)
        var cumulative = 0L
        for (value in 0..255) {
            cumulative += histogram[value]
            if (cumulative >= target) return value
        }
        return 255
    }

    /** 黑白阈值窗口：短边约 1/17.5，钳制 25～75，保持奇数且不超过图片短边。 */
    private fun adaptiveBlockSize(minSide: Int): Int {
        val desired = (minSide / 17.5).roundToInt().coerceIn(25, 75)
        val desiredOdd = if (desired % 2 == 0) desired + 1 else desired
        val maxOdd = when {
            minSide <= 3 -> 3
            minSide % 2 == 1 -> minSide
            else -> minSide - 1
        }
        return min(desiredOdd, max(3, maxOdd))
    }

    /**
     * 在缩小的亮度图上用大核闭运算抹掉文字，再高斯模糊得到平滑背景光照图，
     * 最后放大回原尺寸写入 [destination]（调用方负责 release）。
     */
    private fun estimateBackground(luminance: Mat, destination: Mat) {
        val maxBackgroundSide = 360
        val longest = max(luminance.cols(), luminance.rows()).coerceAtLeast(1)
        val scale = min(1.0, maxBackgroundSide.toDouble() / longest.toDouble())
        val smallWidth = (luminance.cols() * scale).roundToInt().coerceAtLeast(1)
        val smallHeight = (luminance.rows() * scale).roundToInt().coerceAtLeast(1)

        val small = Mat()
        val blurred = Mat()
        var kernel: Mat? = null
        try {
            if (scale < 1.0) {
                Imgproc.resize(
                    luminance,
                    small,
                    Size(smallWidth.toDouble(), smallHeight.toDouble()),
                    0.0,
                    0.0,
                    Imgproc.INTER_AREA,
                )
            } else {
                luminance.copyTo(small)
            }

            val minSmallSide = min(small.cols(), small.rows())
            val kernelSide = (min(11, max(3, minSmallSide / 8)) / 2 * 2 + 1).coerceAtLeast(3)
            kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(kernelSide.toDouble(), kernelSide.toDouble()))
            Imgproc.morphologyEx(small, small, Imgproc.MORPH_CLOSE, kernel)
            Imgproc.GaussianBlur(small, blurred, Size(0.0, 0.0), 8.0)
            Imgproc.resize(
                blurred,
                destination,
                Size(luminance.cols().toDouble(), luminance.rows().toDouble()),
                0.0,
                0.0,
                Imgproc.INTER_LINEAR,
            )
            // 极端暗部防止除零/放大噪声；背景下限 24，纸面区域不受影响。
            Core.max(destination, Scalar(24.0), destination)
        } finally {
            kernel?.release()
            small.release()
            blurred.release()
        }
    }

    private fun moveAtomically(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
