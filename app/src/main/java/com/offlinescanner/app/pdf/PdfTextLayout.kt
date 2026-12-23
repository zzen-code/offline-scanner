package com.offlinescanner.app.pdf

import com.offlinescanner.app.ocr.OcrBox
import kotlin.math.max

data class PdfPoint(
    val x: Float,
    val y: Float,
)

data class PdfTextPlacement(
    /** PDF 页面坐标（左下原点），文字框左下角。 */
    val x: Float,
    val baselineY: Float,
    val fontSize: Float,
    val targetWidth: Float,
    val targetHeight: Float,
)

/**
 * OCR 归一化坐标（左上原点，y 向下）到 PDF 页面坐标（左下原点，y 向上）的纯计算。
 *
 * PDF 页面尺寸与图片等比，通常长边 842pt。文字层不可见，但字体大小、基线和水平缩放
 * 尽量贴合识别框，复制/选中文本时选区会覆盖对应图片区域。
 */
object PdfTextLayout {
    private const val FONT_SIZE_RATIO = 0.82f
    private const val BASELINE_DESCENDER_RATIO = 0.12f
    private const val MIN_HORIZONTAL_SCALE_PERCENT = 10f
    private const val MAX_HORIZONTAL_SCALE_PERCENT = 1000f

    fun normalizedToPdf(
        xNormalized: Float,
        yNormalized: Float,
        pageWidth: Float,
        pageHeight: Float,
    ): PdfPoint = PdfPoint(
        x = xNormalized.coerceIn(0f, 1f) * pageWidth,
        y = (1f - yNormalized.coerceIn(0f, 1f)) * pageHeight,
    )

    fun placement(
        box: OcrBox,
        pageWidth: Float,
        pageHeight: Float,
    ): PdfTextPlacement {
        val left = box.left.coerceIn(0f, 1f) * pageWidth
        val right = box.right.coerceIn(0f, 1f) * pageWidth
        val bottom = (1f - box.bottom.coerceIn(0f, 1f)) * pageHeight
        val top = (1f - box.top.coerceIn(0f, 1f)) * pageHeight
        val targetWidth = max(0f, right - left)
        val targetHeight = max(0f, top - bottom)
        val fontSize = max(1f, targetHeight * FONT_SIZE_RATIO)
        return PdfTextPlacement(
            x = left,
            baselineY = bottom + targetHeight * BASELINE_DESCENDER_RATIO,
            fontSize = fontSize,
            targetWidth = targetWidth,
            targetHeight = targetHeight,
        )
    }

    /**
     * 将文字在字号下的自然宽度拉伸/压缩到识别框宽度，返回 PDF Tz 操作符的百分比。
     */
    fun horizontalScalePercent(naturalWidth: Float, targetWidth: Float): Float {
        if (naturalWidth <= 0f || targetWidth <= 0f) return 100f
        return (targetWidth / naturalWidth * 100f)
            .coerceIn(MIN_HORIZONTAL_SCALE_PERCENT, MAX_HORIZONTAL_SCALE_PERCENT)
    }
}
