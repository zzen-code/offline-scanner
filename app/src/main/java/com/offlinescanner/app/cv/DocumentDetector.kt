package com.offlinescanner.app.cv

import android.graphics.Bitmap
import com.offlinescanner.app.data.NormalizedPoint
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.max
import kotlin.math.roundToInt

data class DetectionResult(
    val corners: List<NormalizedPoint>?,
    val durationMs: Long,
    val frameWidth: Int,
    val frameHeight: Int,
)

/**
 * 文档四边形检测。所有 Mat 都在 finally 中释放，调用方不需要持有任何原生资源。
 *
 * 流程：缩小工作图 -> 灰度 -> 高斯模糊 -> Canny 边缘 -> 闭运算/膨胀 -> 轮廓近似；
 * Canny 未找到时回退到自适应阈值，再筛选面积合理、凸且不退化的最大四边形。
 */
object DocumentDetector {

    fun detect(bitmap: Bitmap, maxWorkingDimension: Int = 800): DetectionResult {
        val startNs = System.nanoTime()
        val corners = detectCorners(bitmap, maxWorkingDimension)
        return DetectionResult(
            corners = corners,
            durationMs = (System.nanoTime() - startNs) / 1_000_000L,
            frameWidth = bitmap.width,
            frameHeight = bitmap.height,
        )
    }

    private fun detectCorners(bitmap: Bitmap, maxWorkingDimension: Int): List<NormalizedPoint>? {
        val rgba = Mat()
        val working = Mat()
        try {
            Utils.bitmapToMat(bitmap, rgba)
            val longest = max(rgba.cols(), rgba.rows())
            if (longest > maxWorkingDimension && maxWorkingDimension > 0) {
                val scale = maxWorkingDimension.toDouble() / longest.toDouble()
                Imgproc.resize(
                    rgba,
                    working,
                    Size((rgba.cols() * scale).roundToInt().coerceAtLeast(1).toDouble(), (rgba.rows() * scale).roundToInt().coerceAtLeast(1).toDouble()),
                    0.0,
                    0.0,
                    Imgproc.INTER_AREA,
                )
            } else {
                rgba.copyTo(working)
            }

            val gray = Mat()
            val blurred = Mat()
            val edges = Mat()
            val adaptive = Mat()
            try {
                Imgproc.cvtColor(working, gray, Imgproc.COLOR_RGBA2GRAY)
                Imgproc.GaussianBlur(gray, blurred, Size(5.0, 5.0), 0.0)

                Imgproc.Canny(blurred, edges, 45.0, 140.0, 3, false)
                val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(5.0, 5.0))
                try {
                    Imgproc.morphologyEx(edges, edges, Imgproc.MORPH_CLOSE, kernel, Point(-1.0, -1.0), 1)
                    Imgproc.dilate(edges, edges, kernel, Point(-1.0, -1.0), 1)

                    findLargestQuad(edges, working.cols(), working.rows())?.let { return it }

                    // 低对比度或阴影边界在 Canny 下容易断线，回退到自适应阈值。
                    Imgproc.adaptiveThreshold(
                        blurred,
                        adaptive,
                        255.0,
                        Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C,
                        Imgproc.THRESH_BINARY,
                        31,
                        12.0,
                    )
                    Imgproc.morphologyEx(adaptive, adaptive, Imgproc.MORPH_CLOSE, kernel, Point(-1.0, -1.0), 1)
                    findLargestQuad(adaptive, working.cols(), working.rows())?.let { return it }

                    // 更稳的兜底：亮纸面/深色桌面场景下用 Otsu 得到纸面亮区，再闭运算抹掉文字。
                    Imgproc.threshold(blurred, adaptive, 0.0, 255.0, Imgproc.THRESH_BINARY or Imgproc.THRESH_OTSU)
                    Imgproc.morphologyEx(adaptive, adaptive, Imgproc.MORPH_CLOSE, kernel, Point(-1.0, -1.0), 1)
                } finally {
                    kernel.release()
                }
                return findLargestQuad(adaptive, working.cols(), working.rows())
            } finally {
                gray.release()
                blurred.release()
                edges.release()
                adaptive.release()
            }
        } finally {
            rgba.release()
            working.release()
        }
    }

    private fun findLargestQuad(mask: Mat, width: Int, height: Int): List<NormalizedPoint>? {
        if (width <= 0 || height <= 0) return null
        val frameArea = width.toDouble() * height.toDouble()
        val contours = ArrayList<MatOfPoint>()
        val hierarchy = Mat()
        var best: List<NormalizedPoint>? = null
        var bestArea = 0.0
        try {
            Imgproc.findContours(
                mask,
                contours,
                hierarchy,
                Imgproc.RETR_EXTERNAL,
                Imgproc.CHAIN_APPROX_SIMPLE,
            )
            for (contour in contours) {
                try {
                    val area = Imgproc.contourArea(contour)
                    if (area < frameArea * 0.05 || area > frameArea * 0.985) continue

                    val rect = Imgproc.boundingRect(contour)
                    val touchesAllBorders = rect.x <= 1 && rect.y <= 1 &&
                        rect.x + rect.width >= width - 1 && rect.y + rect.height >= height - 1
                    if (touchesAllBorders) continue

                    val curve = MatOfPoint2f(*contour.toArray())
                    val approx = MatOfPoint2f()
                    try {
                        val perimeter = Imgproc.arcLength(curve, true)
                        Imgproc.approxPolyDP(curve, approx, 0.02 * perimeter, true)
                        if (approx.total() == 4L) {
                            val points = approx.toArray()
                            val corners = DocumentGeometry.orderCorners(
                                points.map { point ->
                                    NormalizedPoint(
                                        x = (point.x / width).toFloat(),
                                        y = (point.y / height).toFloat(),
                                    )
                                },
                            )
                            if (DocumentGeometry.isValidQuad(corners, minArea = 0.04f) && area > bestArea) {
                                best = corners
                                bestArea = area
                            }
                        }
                    } finally {
                        curve.release()
                        approx.release()
                    }
                } finally {
                    contour.release()
                }
            }
        } finally {
            hierarchy.release()
            contours.forEach { contour -> runCatching { contour.release() } }
        }
        return best
    }
}
