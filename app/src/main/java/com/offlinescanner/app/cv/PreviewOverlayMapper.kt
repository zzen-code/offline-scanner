package com.offlinescanner.app.cv

import com.offlinescanner.app.data.NormalizedPoint
import kotlin.math.max

/**
 * 将“正向分析帧”的归一化角点映射到 PreviewView 的像素坐标。
 *
 * PreviewView 使用 FILL_CENTER：先等比放大到完全覆盖视图，再居中裁剪，
 * 所以显示区域可能超出视图边界。这里按该规则计算显示矩形，因此裁剪偏移也被正确处理。
 * 前置摄像头预览会水平镜像，而 ImageAnalysis 原始帧不镜像，因此前置时需翻转 x。
 */
object PreviewOverlayMapper {

    fun mapToView(
        corners: List<NormalizedPoint>,
        frameAspectRatio: Float,
        viewWidth: Float,
        viewHeight: Float,
        mirroredHorizontally: Boolean = false,
    ): List<PixelPoint>? {
        if (corners.size != 4 || viewWidth <= 0f || viewHeight <= 0f) return null
        if (!frameAspectRatio.isFinite() || frameAspectRatio <= 0f) return null

        // 把分析帧高度视为 1、宽度视为 frameAspectRatio，再以 FILL_CENTER 等比放大。
        val scale = max(viewWidth / frameAspectRatio, viewHeight)
        val displayedWidth = frameAspectRatio * scale
        val displayedHeight = scale
        val left = (viewWidth - displayedWidth) / 2f
        val top = (viewHeight - displayedHeight) / 2f

        return corners.map { point ->
            val normalizedX = if (mirroredHorizontally) 1f - point.x else point.x
            PixelPoint(
                x = left + normalizedX * displayedWidth,
                y = top + point.y * displayedHeight,
            )
        }
    }
}
