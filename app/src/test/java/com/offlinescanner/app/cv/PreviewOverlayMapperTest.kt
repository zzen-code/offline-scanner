package com.offlinescanner.app.cv

import com.offlinescanner.app.data.defaultPageCorners
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PreviewOverlayMapperTest {

    @Test
    fun fitCenterShowsWholePortraitPreviewWithTopBottomLetterbox() {
        // 正向分析帧为 4:3 竖屏，宽高比 0.75；1080×1920 视图中完整显示为 1080×1440，上下各留 240px 黑边。
        val mapped = PreviewOverlayMapper.mapToView(
            corners = defaultPageCorners(),
            frameAspectRatio = 0.75f,
            viewWidth = 1080f,
            viewHeight = 1920f,
        )!!
        assertPoint(mapped[0], 0f, 240f)
        assertPoint(mapped[1], 1080f, 240f)
        assertPoint(mapped[2], 1080f, 1680f)
        assertPoint(mapped[3], 0f, 1680f)
    }

    @Test
    fun fitCenterShowsWholeLandscapePreviewWithLeftRightLetterbox() {
        // 4:3 横屏分析帧在 1920×1080 视图中完整显示为 1440×1080，左右各留 240px。
        val mapped = PreviewOverlayMapper.mapToView(
            corners = defaultPageCorners(),
            frameAspectRatio = 4f / 3f,
            viewWidth = 1920f,
            viewHeight = 1080f,
        )!!
        assertPoint(mapped[0], 240f, 0f)
        assertPoint(mapped[1], 1680f, 0f)
        assertPoint(mapped[2], 1680f, 1080f)
        assertPoint(mapped[3], 240f, 1080f)
    }

    @Test
    fun fillCenterStillSupportsLegacyCenterCropMapping() {
        // FILL_CENTER 兼容模式：1080×1920 视图中上下裁掉左右各 180px。
        val mapped = PreviewOverlayMapper.mapToView(
            corners = defaultPageCorners(),
            frameAspectRatio = 0.75f,
            viewWidth = 1080f,
            viewHeight = 1920f,
            scaleType = PreviewScaleType.FILL_CENTER,
        )!!
        assertPoint(mapped[0], -180f, 0f)
        assertPoint(mapped[1], 1260f, 0f)
        assertPoint(mapped[2], 1260f, 1920f)
        assertPoint(mapped[3], -180f, 1920f)
    }

    @Test
    fun fillCenterCropsTopAndBottomInWideView() {
        val mapped = PreviewOverlayMapper.mapToView(
            corners = defaultPageCorners(),
            frameAspectRatio = 4f / 3f,
            viewWidth = 1920f,
            viewHeight = 1080f,
            scaleType = PreviewScaleType.FILL_CENTER,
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
        assertPoint(mapped[0], 1080f, 240f)
        assertPoint(mapped[1], 0f, 240f)
        assertPoint(mapped[2], 0f, 1680f)
        assertPoint(mapped[3], 1080f, 1680f)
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
