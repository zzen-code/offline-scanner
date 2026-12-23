package com.offlinescanner.app.cv

import com.offlinescanner.app.data.defaultPageCorners
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PreviewOverlayMapperTest {

    @Test
    fun fillCenterCropsLeftAndRightInPortraitView() {
        // 正向分析帧为 4:3 竖屏，宽高比 0.75；1080×1920 视图中等比放大到高度后左右各裁掉 180px。
        val mapped = PreviewOverlayMapper.mapToView(
            corners = defaultPageCorners(),
            frameAspectRatio = 0.75f,
            viewWidth = 1080f,
            viewHeight = 1920f,
        )!!
        assertPoint(mapped[0], -180f, 0f)
        assertPoint(mapped[1], 1260f, 0f)
        assertPoint(mapped[2], 1260f, 1920f)
        assertPoint(mapped[3], -180f, 1920f)
    }

    @Test
    fun fillCenterCropsTopAndBottomInWideView() {
        // 4:3 横屏分析帧在 1920×1080 视图中放大到宽度后上下各裁掉 180px。
        val mapped = PreviewOverlayMapper.mapToView(
            corners = defaultPageCorners(),
            frameAspectRatio = 4f / 3f,
            viewWidth = 1920f,
            viewHeight = 1080f,
        )!!
        assertPoint(mapped[0], 0f, -180f)
        assertPoint(mapped[1], 1920f, -180f)
        assertPoint(mapped[2], 1920f, 1260f)
        assertPoint(mapped[3], 0f, 1260f)
    }

    @Test
    fun mirroredPreviewFlipsHorizontalCoordinates() {
        val mapped = PreviewOverlayMapper.mapToView(
            corners = defaultPageCorners(),
            frameAspectRatio = 0.75f,
            viewWidth = 1080f,
            viewHeight = 1920f,
            mirroredHorizontally = true,
        )!!
        assertPoint(mapped[0], 1260f, 0f)
        assertPoint(mapped[1], -180f, 0f)
        assertPoint(mapped[2], -180f, 1920f)
        assertPoint(mapped[3], 1260f, 1920f)
    }

    @Test
    fun invalidAspectOrViewReturnsNull() {
        assertNull(
            PreviewOverlayMapper.mapToView(defaultPageCorners(), 0f, 1080f, 1920f),
        )
        assertNull(
            PreviewOverlayMapper.mapToView(defaultPageCorners(), 0.75f, 0f, 1920f),
        )
        assertNull(
            PreviewOverlayMapper.mapToView(defaultPageCorners().take(3), 0.75f, 1080f, 1920f),
        )
    }

    private fun assertPoint(actual: PixelPoint, expectedX: Float, expectedY: Float) {
        assertEquals(expectedX, actual.x, 0.01f)
        assertEquals(expectedY, actual.y, 0.01f)
    }
}
