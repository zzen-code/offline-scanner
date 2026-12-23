package com.offlinescanner.app.cv

import com.offlinescanner.app.data.NormalizedPoint
import com.offlinescanner.app.data.defaultPageCorners
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentGeometryTest {

    @Test
    fun orderCornersReturnsStableTopLeftTopRightBottomRightBottomLeft() {
        val topLeft = NormalizedPoint(0.12f, 0.08f)
        val topRight = NormalizedPoint(0.91f, 0.13f)
        val bottomRight = NormalizedPoint(0.87f, 0.92f)
        val bottomLeft = NormalizedPoint(0.08f, 0.86f)

        val shuffled = listOf(bottomRight, topLeft, bottomLeft, topRight)
        val ordered = DocumentGeometry.orderCorners(shuffled)

        assertEquals(listOf(topLeft, topRight, bottomRight, bottomLeft), ordered)
    }

    @Test
    fun normalizedAndPixelCoordinatesRoundTrip() {
        val original = NormalizedPoint(0.25f, 0.75f)
        val pixel = DocumentGeometry.normalizedToPixel(original, width = 3000, height = 4000)
        assertEquals(750f, pixel.x, 0.001f)
        assertEquals(3000f, pixel.y, 0.001f)

        val roundTrip = DocumentGeometry.pixelToNormalized(pixel, width = 3000, height = 4000)
        assertEquals(original.x, roundTrip.x, 0.0001f)
        assertEquals(original.y, roundTrip.y, 0.0001f)

        val clamped = DocumentGeometry.clampNormalized(NormalizedPoint(-0.2f, 1.4f))
        assertEquals(0f, clamped.x, 0f)
        assertEquals(1f, clamped.y, 0f)
    }

    @Test
    fun targetSizeKeepsRealPixelDimensionsAndCapsLongEdge() {
        // 3000×4000 原图、整页四角：长边 4000 超过 3500，按比例缩到 2625×3500。
        assertEquals(
            TargetSize(2625, 3500),
            DocumentGeometry.targetSize(defaultPageCorners(), sourceWidth = 3000, sourceHeight = 4000),
        )

        // 原图小于上限时不做任何放大。
        assertEquals(
            TargetSize(800, 1200),
            DocumentGeometry.targetSize(defaultPageCorners(), sourceWidth = 800, sourceHeight = 1200),
        )

        // 对 300×400 原图显式设置长边上限 200：150×200。
        assertEquals(
            TargetSize(150, 200),
            DocumentGeometry.targetSize(
                defaultPageCorners(),
                sourceWidth = 300,
                sourceHeight = 400,
                maxLongEdge = 200,
            ),
        )

        // 四角内缩时按实际边长的最大值确定宽高；透视四边形四边不等长时取对边较长者。
        val cropped = listOf(
            NormalizedPoint(0.1f, 0.1f),
            NormalizedPoint(0.9f, 0.1f),
            NormalizedPoint(0.9f, 0.9f),
            NormalizedPoint(0.1f, 0.9f),
        )
        assertEquals(
            TargetSize(800, 800),
            DocumentGeometry.targetSize(cropped, sourceWidth = 1000, sourceHeight = 1000),
        )

        val perspective = listOf(
            NormalizedPoint(0.1f, 0.1f),
            NormalizedPoint(0.9f, 0.12f),
            NormalizedPoint(0.88f, 0.9f),
            NormalizedPoint(0.12f, 0.88f),
        )
        assertEquals(
            TargetSize(800, 780),
            DocumentGeometry.targetSize(perspective, sourceWidth = 1000, sourceHeight = 1000),
        )
    }

    @Test
    fun invalidQuadIsRejectedByValidationAndTargetSize() {
        val valid = defaultPageCorners()
        assertTrue(DocumentGeometry.isValidQuad(valid))
        assertEquals(1f, DocumentGeometry.quadArea(valid), 0.0001f)
        assertTrue(DocumentGeometry.isConvex(valid))

        // 越界角点
        val outOfBounds = listOf(
            NormalizedPoint(-0.01f, 0.1f),
            NormalizedPoint(0.9f, 0.1f),
            NormalizedPoint(0.9f, 0.9f),
            NormalizedPoint(0.1f, 0.9f),
        )
        assertFalse(DocumentGeometry.isValidQuad(outOfBounds))
        assertNull(DocumentGeometry.targetSize(outOfBounds, 1000, 1000))

        // 退化：重复点 / 面积为 0
        val degenerate = listOf(
            NormalizedPoint(0.2f, 0.2f),
            NormalizedPoint(0.8f, 0.2f),
            NormalizedPoint(0.2f, 0.2f),
            NormalizedPoint(0.8f, 0.2f),
        )
        assertFalse(DocumentGeometry.isValidQuad(degenerate))
        assertNull(DocumentGeometry.targetSize(degenerate, 1000, 1000))

        // 凹四边形
        val concave = listOf(
            NormalizedPoint(0.1f, 0.1f),
            NormalizedPoint(0.9f, 0.1f),
            NormalizedPoint(0.5f, 0.5f),
            NormalizedPoint(0.1f, 0.9f),
        )
        assertFalse(DocumentGeometry.isValidQuad(concave))

        // 角点环方向反了（TL→BL→BR→TR），不符合固定的 TL/TR/BR/BL 顺时针约定
        val reversedOrder = listOf(
            NormalizedPoint(0.1f, 0.1f),
            NormalizedPoint(0.1f, 0.9f),
            NormalizedPoint(0.9f, 0.9f),
            NormalizedPoint(0.9f, 0.1f),
        )
        assertFalse(DocumentGeometry.isValidQuad(reversedOrder))
        assertNull(DocumentGeometry.targetSize(reversedOrder, 1000, 1000))

        // 自相交的蝴蝶结（两条对角线交叉）
        val bowTie = listOf(
            NormalizedPoint(0.1f, 0.1f),
            NormalizedPoint(0.9f, 0.9f),
            NormalizedPoint(0.1f, 0.9f),
            NormalizedPoint(0.9f, 0.1f),
        )
        assertFalse(DocumentGeometry.isValidQuad(bowTie))

        // 面积低于阈值
        val tiny = listOf(
            NormalizedPoint(0.5f, 0.5f),
            NormalizedPoint(0.52f, 0.5f),
            NormalizedPoint(0.52f, 0.52f),
            NormalizedPoint(0.5f, 0.52f),
        )
        assertFalse(DocumentGeometry.isValidQuad(tiny))
        assertNull(DocumentGeometry.targetSize(tiny, 4000, 4000))

        // 少于 4 点
        assertFalse(DocumentGeometry.isValidQuad(valid.take(3)))
        assertNull(DocumentGeometry.targetSize(emptyList(), 1000, 1000))
        assertNotNull(DocumentGeometry.orderCorners(valid))
    }

    @Test
    fun polygonSimplificationRemovesMinorHullVerticesToFour() {
        // 矩形上边多出一个共线/近共线顶点，最小耳面积应优先被删除。
        val pentagon = listOf(
            NormalizedPoint(0.1f, 0.1f),
            NormalizedPoint(0.52f, 0.103f),
            NormalizedPoint(0.9f, 0.1f),
            NormalizedPoint(0.9f, 0.9f),
            NormalizedPoint(0.1f, 0.9f),
        )
        val simplified = DocumentGeometry.simplifyPolygonToQuad(pentagon)!!
        assertEquals(4, simplified.size)
        assertEquals(defaultPageCornersLike(0.1f, 0.1f, 0.9f, 0.9f), simplified)

        // 六边形：两侧各一个很小凸起，应恢复为 0.1～0.9 的主四边形。
        val hexagon = listOf(
            NormalizedPoint(0.1f, 0.1f),
            NormalizedPoint(0.5f, 0.105f),
            NormalizedPoint(0.9f, 0.1f),
            NormalizedPoint(0.905f, 0.5f),
            NormalizedPoint(0.9f, 0.9f),
            NormalizedPoint(0.1f, 0.9f),
        )
        val simplifiedHexagon = DocumentGeometry.simplifyPolygonToQuad(hexagon)!!
        assertEquals(defaultPageCornersLike(0.1f, 0.1f, 0.9f, 0.9f), simplifiedHexagon)

        assertNull(DocumentGeometry.simplifyPolygonToQuad(pentagon.take(3)))
        assertNull(
            DocumentGeometry.simplifyPolygonToQuad(
                listOf(
                    NormalizedPoint(0.1f, 0.1f),
                    NormalizedPoint(0.9f, 0.1f),
                    NormalizedPoint(0.9f, 0.1f),
                    NormalizedPoint(0.1f, 0.9f),
                ),
            ),
        )
    }

    @Test
    fun aspectRatioRejectsOverlyElongatedOrDegenerateQuad() {
        assertTrue(DocumentGeometry.isReasonableAspect(defaultPageCorners(), 3000, 4000))

        // 很窄的长条：长度约为宽度的 6.7 倍，超过 4 倍阈值。
        val narrowStrip = listOf(
            NormalizedPoint(0.45f, 0.05f),
            NormalizedPoint(0.55f, 0.05f),
            NormalizedPoint(0.55f, 0.95f),
            NormalizedPoint(0.45f, 0.95f),
        )
        assertFalse(DocumentGeometry.isReasonableAspect(narrowStrip, 3000, 4000))
        assertFalse(DocumentGeometry.isReasonableAspect(narrowStrip, 3000, 4000, maxRatio = 4f))

        // 横向票据/PPT 比例可以正常通过。
        val wide = listOf(
            NormalizedPoint(0.05f, 0.3f),
            NormalizedPoint(0.95f, 0.3f),
            NormalizedPoint(0.95f, 0.7f),
            NormalizedPoint(0.05f, 0.7f),
        )
        assertTrue(DocumentGeometry.isReasonableAspect(wide, 3000, 4000, maxRatio = 4f))
        assertNull(DocumentGeometry.aspectRatio(narrowStrip.take(3), 3000, 4000))
    }

    @Test
    fun borderEdgeSharingQuadIsRejected() {
        // 亮桌面与纸张误连通时，Otsu 外轮廓可能借用右侧画框形成伪四边形。
        val borrowedFrameEdge = listOf(
            NormalizedPoint(0.3f, 0.08f),
            NormalizedPoint(1f, 0f),
            NormalizedPoint(1f, 1f),
            NormalizedPoint(0.27f, 0.8f),
        )
        assertTrue(DocumentGeometry.sharesImageBorderEdge(borrowedFrameEdge))

        val inset = listOf(
            NormalizedPoint(0.1f, 0.1f),
            NormalizedPoint(0.9f, 0.1f),
            NormalizedPoint(0.9f, 0.9f),
            NormalizedPoint(0.1f, 0.9f),
        )
        assertFalse(DocumentGeometry.sharesImageBorderEdge(inset))
        assertFalse(DocumentGeometry.sharesImageBorderEdge(inset.take(3)))
    }

    private fun defaultPageCornersLike(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
    ): List<NormalizedPoint> = listOf(
        NormalizedPoint(left, top),
        NormalizedPoint(right, top),
        NormalizedPoint(right, bottom),
        NormalizedPoint(left, bottom),
    )
}
