package com.offlinescanner.app.cv

import com.offlinescanner.app.data.NormalizedPoint
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

data class PixelPoint(
    val x: Float,
    val y: Float,
)

data class TargetSize(
    val width: Int,
    val height: Int,
)

/**
 * 与 Android/OpenCV 无关的纯几何逻辑，可直接在 JVM 单元测试中验证。
 * 角点统一按“左上、右上、右下、左下”顺序，坐标为相对正向原图的 0.0～1.0 归一化值。
 */
object DocumentGeometry {

    /** 成品图长边上限。低于该值时保持裁剪区域真实像素尺寸，不做无意义放大。 */
    const val DEFAULT_MAX_LONG_EDGE = 3500

    /** 有效裁剪区域的最小归一化面积；过滤退化四边形。 */
    const val DEFAULT_MIN_AREA = 0.005f

    private const val EPSILON = 1e-6f

    /**
     * 稳定排序四角：
     * 1. 以质心为中心按屏幕坐标系角度排序，得到顺时针环；
     * 2. 把 x+y 最小（并列时更靠上、再更靠左）的点作为左上角起点。
     */
    fun orderCorners(points: List<NormalizedPoint>): List<NormalizedPoint> {
        if (points.size != 4) return points
        val centerX = points.sumOf { it.x.toDouble() } / 4.0
        val centerY = points.sumOf { it.y.toDouble() } / 4.0
        val sorted = points.sortedWith(
            compareBy<NormalizedPoint> { atan2(it.y - centerY, it.x - centerX) }
                .thenBy { it.y }
                .thenBy { it.x },
        )
        val start = sorted.indices.minWithOrNull(
            compareBy<Int> { sorted[it].x + sorted[it].y }
                .thenBy { sorted[it].y }
                .thenBy { sorted[it].x },
        ) ?: 0
        return List(4) { sorted[(start + it) % 4] }
    }

    fun normalizedToPixel(point: NormalizedPoint, width: Int, height: Int): PixelPoint =
        PixelPoint(point.x * width, point.y * height)

    fun pixelToNormalized(point: PixelPoint, width: Int, height: Int): NormalizedPoint =
        NormalizedPoint(point.x / width, point.y / height)

    fun clampNormalized(point: NormalizedPoint): NormalizedPoint =
        NormalizedPoint(point.x.coerceIn(0f, 1f), point.y.coerceIn(0f, 1f))

    fun distance(a: PixelPoint, b: PixelPoint): Double =
        hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble())

    /** 归一化四边形的鞋带面积，范围 0.0～1.0。 */
    fun quadArea(corners: List<NormalizedPoint>): Float {
        if (corners.size != 4) return 0f
        var sum = 0.0
        for (i in 0 until 4) {
            val current = corners[i]
            val next = corners[(i + 1) % 4]
            sum += current.x.toDouble() * next.y.toDouble() - next.x.toDouble() * current.y.toDouble()
        }
        return (abs(sum) / 2.0).toFloat()
    }

    /** 依次检查相邻边的叉积，要求同向且没有共线顶点。 */
    fun isConvex(corners: List<NormalizedPoint>): Boolean {
        if (corners.size != 4) return false
        var sign = 0f
        for (i in 0 until 4) {
            val a = corners[i]
            val b = corners[(i + 1) % 4]
            val c = corners[(i + 2) % 4]
            val cross = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x)
            if (abs(cross) <= EPSILON) return false
            val currentSign = if (cross > 0f) 1f else -1f
            if (sign == 0f) {
                sign = currentSign
            } else if (currentSign != sign) {
                return false
            }
        }
        return true
    }

    /** 越界、共线/退化、凹四边形或自相交环都会返回 false。 */
    fun isValidQuad(
        corners: List<NormalizedPoint>,
        minArea: Float = DEFAULT_MIN_AREA,
    ): Boolean {
        if (corners.size != 4) return false
        if (corners.any { !it.x.isFinite() || !it.y.isFinite() }) return false
        if (corners.any { it.x < 0f || it.x > 1f || it.y < 0f || it.y > 1f }) return false
        val area = quadArea(corners)
        if (!area.isFinite() || area < minArea || area > 1.0001f) return false
        if (!isConvex(corners)) return false
        return turnsClockwise(corners)
    }

    /**
     * 固定角点顺序 TL→TR→BR→BL 在屏幕坐标系（y 向下）中应为顺时针，
     * 即每个相邻边叉积都为正。反向或自相交的环会被拒绝。
     */
    private fun turnsClockwise(corners: List<NormalizedPoint>): Boolean {
        for (i in 0 until 4) {
            val a = corners[i]
            val b = corners[(i + 1) % 4]
            val c = corners[(i + 2) % 4]
            val cross = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x)
            if (cross <= EPSILON) return false
        }
        return true
    }

    /**
     * 按原图四边实际像素距离计算目标画布：
     * - 宽取上/下边长度的较大值，高取左/右边长度的较大值；
     * - 长边超过 maxLongEdge 时等比缩小到上限，低于上限时不放大；
     * - 先校验角点，非法四边形返回 null。
     */
    fun targetSize(
        corners: List<NormalizedPoint>,
        sourceWidth: Int,
        sourceHeight: Int,
        maxLongEdge: Int = DEFAULT_MAX_LONG_EDGE,
        minArea: Float = DEFAULT_MIN_AREA,
    ): TargetSize? {
        if (sourceWidth <= 0 || sourceHeight <= 0 || maxLongEdge <= 0) return null
        if (!isValidQuad(corners, minArea)) return null

        val topLeft = normalizedToPixel(corners[0], sourceWidth, sourceHeight)
        val topRight = normalizedToPixel(corners[1], sourceWidth, sourceHeight)
        val bottomRight = normalizedToPixel(corners[2], sourceWidth, sourceHeight)
        val bottomLeft = normalizedToPixel(corners[3], sourceWidth, sourceHeight)

        val width = max(distance(topLeft, topRight), distance(bottomLeft, bottomRight))
            .roundToInt().coerceAtLeast(1)
        val height = max(distance(topLeft, bottomLeft), distance(topRight, bottomRight))
            .roundToInt().coerceAtLeast(1)

        val longEdge = max(width, height)
        if (longEdge <= maxLongEdge) {
            return TargetSize(width, height)
        }

        val scale = maxLongEdge.toDouble() / longEdge.toDouble()
        return TargetSize(
            width = (width * scale).roundToInt().coerceAtLeast(1),
            height = (height * scale).roundToInt().coerceAtLeast(1),
        )
    }
}
