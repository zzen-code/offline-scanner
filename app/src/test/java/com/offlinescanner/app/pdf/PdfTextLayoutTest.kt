package com.offlinescanner.app.pdf

import com.offlinescanner.app.ocr.OcrBox
import org.junit.Assert.assertEquals
import org.junit.Test

class PdfTextLayoutTest {

    @Test
    fun normalizedTopLeftBecomesPdfLeftBottomCoordinate() {
        val point = PdfTextLayout.normalizedToPdf(
            xNormalized = 0.1f,
            yNormalized = 0.2f,
            pageWidth = 600f,
            pageHeight = 800f,
        )
        assertEquals(60f, point.x, 0.001f)
        // y 轴翻转：距顶部 20% 即距底部 80%。
        assertEquals(640f, point.y, 0.001f)
    }

    @Test
    fun ocrBoxMapsToPlacementWithPdfBottomOrigin() {
        val placement = PdfTextLayout.placement(
            box = OcrBox(left = 0.1f, top = 0.2f, right = 0.5f, bottom = 0.3f),
            pageWidth = 600f,
            pageHeight = 800f,
        )
        assertEquals(60f, placement.x, 0.001f)
        assertEquals(240f, placement.targetWidth, 0.001f)
        assertEquals(80f, placement.targetHeight, 0.001f)
        assertEquals(65.6f, placement.fontSize, 0.001f)
        // bottom 距顶部 30%，即 PDF 底部 70%：560pt；基线再加框高的 12%。
        assertEquals(569.6f, placement.baselineY, 0.001f)
    }

    @Test
    fun horizontalScalingFitsNaturalTextToBoxWidth() {
        assertEquals(200f, PdfTextLayout.horizontalScalePercent(120f, 240f), 0.001f)
        assertEquals(50f, PdfTextLayout.horizontalScalePercent(200f, 100f), 0.001f)
        assertEquals(100f, PdfTextLayout.horizontalScalePercent(0f, 100f), 0.001f)
        assertEquals(100f, PdfTextLayout.horizontalScalePercent(100f, 0f), 0.001f)
        assertEquals(10f, PdfTextLayout.horizontalScalePercent(1000f, 1f), 0.001f)
        assertEquals(1000f, PdfTextLayout.horizontalScalePercent(1f, 1000f), 0.001f)
    }

    @Test
    fun fullPageBoxMapsToExactPdfPage() {
        val placement = PdfTextLayout.placement(
            box = OcrBox(0f, 0f, 1f, 1f),
            pageWidth = 595f,
            pageHeight = 842f,
        )
        assertEquals(0f, placement.x, 0.001f)
        assertEquals(595f, placement.targetWidth, 0.001f)
        assertEquals(842f, placement.targetHeight, 0.001f)
        assertEquals(842f * 0.12f, placement.baselineY, 0.001f)
    }
}
