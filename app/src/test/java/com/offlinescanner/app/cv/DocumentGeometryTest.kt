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
}
