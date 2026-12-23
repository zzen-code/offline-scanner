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

    const val PROCESSED_JPEG_QUALITY = 92
    private const val MAX_PREVIEW_INPUT_DIMENSION = 1200

    fun detectRawCorners(rawFile: File): DetectionResult? {
        if (!rawFile.isFile) return null
        val sample = ImageSampling.decodeSampledBitmap(rawFile, 1600) ?: return null
        try {
            return DocumentDetector.detect(sample, maxWorkingDimension = 800)
        } finally {
            sample.recycle()
        }
    }

    /** 低分辨率预览，用于裁剪页快速看滤镜效果。 */
    fun renderPreview(
        rawFile: File,
        corners: List<NormalizedPoint>,
        filter: FilterType,
        maxDimension: Int = 900,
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
     * 增亮增强：LAB 亮度通道做背景光照估计并去除阴影 -> CLAHE 局部对比度 -> 轻微 USM 锐化。
     * 仅调整 L 通道，保留 A/B 色度，避免文档底色偏色。
     */
    private fun applyEnhance(sourceBgr: Mat): Mat {
        val lab = Mat()
        val l = Mat()
        val a = Mat()
        val b = Mat()
        val background = Mat()
        val normalizedL = Mat()
        val claheL = Mat()
        val merged = Mat()
        val output = Mat()
        val blurred = Mat()
        var success = false
        try {
            Imgproc.cvtColor(sourceBgr, lab, Imgproc.COLOR_BGR2Lab)
            Core.split(lab, listOf(l, a, b))
            lab.release()

            estimateBackground(l, background)
            Core.divide(l, background, normalizedL, 255.0)

            val clahe = Imgproc.createCLAHE(2.0, Size(8.0, 8.0))
            clahe.apply(normalizedL, claheL)

            Core.merge(listOf(claheL, a, b), merged)
            Imgproc.cvtColor(merged, output, Imgproc.COLOR_Lab2BGR)

            // 轻微 USM：1.25 * 原图 - 0.25 * 高斯模糊，避免细笔画出现白边。
            Imgproc.GaussianBlur(output, blurred, Size(0.0, 0.0), 1.0)
            Core.addWeighted(output, 1.25, blurred, -0.25, 0.0, output)
            success = true
            return output
        } finally {
            if (!success) output.release()
            lab.release()
            l.release()
            a.release()
            b.release()
            background.release()
            normalizedL.release()
            claheL.release()
            merged.release()
            blurred.release()
        }
    }

    /**
     * 黑白文档：先估计并除以背景光照去除阴影，再做温和的高斯自适应阈值。
     * 阈值窗口较大且不做腐蚀，避免大面积噪点与细笔画断裂。
     */
    private fun applyBlackWhite(sourceBgr: Mat): Mat {
        val gray = Mat()
        val background = Mat()
        val normalized = Mat()
        val blurred = Mat()
        val binary = Mat()
        val output = Mat()
        var success = false
        try {
            Imgproc.cvtColor(sourceBgr, gray, Imgproc.COLOR_BGR2GRAY)
            estimateBackground(gray, background)
            Core.divide(gray, background, normalized, 255.0)
            Imgproc.GaussianBlur(normalized, blurred, Size(3.0, 3.0), 0.0)

            val minSide = min(blurred.cols(), blurred.rows())
            val blockSize = (min(41, max(3, (minSide / 20) or 1)) or 1)
            Imgproc.adaptiveThreshold(
                blurred,
                binary,
                255.0,
                Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C,
                Imgproc.THRESH_BINARY,
                blockSize,
                12.0,
            )
            Imgproc.cvtColor(binary, output, Imgproc.COLOR_GRAY2BGR)
            success = true
            return output
        } finally {
            if (!success) output.release()
            gray.release()
            background.release()
            normalized.release()
            blurred.release()
            binary.release()
        }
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
