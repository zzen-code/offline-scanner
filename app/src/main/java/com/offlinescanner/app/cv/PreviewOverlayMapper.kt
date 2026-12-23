package com.offlinescanner.app.cv

import com.offlinescanner.app.data.NormalizedPoint
import kotlin.math.max
import kotlin.math.min

enum class PreviewScaleType {
    FIT_CENTER,
    FILL_CENTER,
}

/**
 * 将“正向分析帧”的归一化角点映射到 PreviewView 的像素坐标。
 *
 * 当前相机使用 PreviewView.ScaleType.FIT_CENTER：完整显示整幅 4:3 取景画面，
 * 视图比例不一致时上下或左右留黑，不进行裁剪。叠加框必须使用同一规则，
 * 把角点放进画面实际显示的矩形内。FILL_CENTER 仅作为兼容模式保留。
 *
 * 前置摄像头预览会水平镜像，而 ImageAnalysis 原始帧不镜像，因此前置时需翻转 x。
 */
object PreviewOverlayMapper {

    fun mapToView(
        corners: List<NormalizedPoint>,
        frameAspectRatio: Float,
        viewWidth: Float,
        viewHeight: Float,
        scaleType: PreviewScaleType = PreviewScaleType.FIT_CENTER,
        mirroredHorizontally: Boolean = false,
    ): List<PixelPoint>? {
        if (corners.size != 4 || viewWidth <= 0f || viewHeight <= 0f) return null
        if (!frameAspectRatio.isFinite() || frameAspectRatio <= 0f) return null

        // 把分析帧高度视为 1、宽度视为 frameAspectRatio；FIT_CENTER 取较小缩放，FILL_CENTER 取较大缩放。
        val scale = when (scaleType) {
            PreviewScaleType.FIT_CENTER -> min(viewWidth / frameAspectRatio, viewHeight)
            PreviewScaleType.FILL_CENTER -> max(viewWidth / frameAspectRatio, viewHeight)
        }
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
