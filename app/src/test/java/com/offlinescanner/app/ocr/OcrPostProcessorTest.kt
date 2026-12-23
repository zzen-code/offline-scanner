package com.offlinescanner.app.ocr

import com.offlinescanner.app.data.NormalizedPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.FloatBuffer

class OcrPostProcessorTest {

    @Test
    fun ctcDecodeCollapsesRepeatsSkipsBlankAndKeepsRepeatedCharacterAfterBlank() {
        val alphabet = listOf("", "你", "好", " ", "A")
        val steps = 8
        val classes = alphabet.size
        val probs = FloatArray(steps * classes)
        val ids = intArrayOf(1, 2, 2, 0, 1, 2, 3, 4)
        val scores = floatArrayOf(0.9f, 0.8f, 0.7f, 0.95f, 0.9f, 0.8f, 0.7f, 0.6f)
        for (step in 0 until steps) {
            probs[step * classes + ids[step]] = scores[step]
            // 其余类别放低分，确保 argmax 明确。
            for (c in 0 until classes) {
                if (c != ids[step]) probs[step * classes + c] = 0.001f
            }
        }

        val result = CtcDecoder.decode(probs, steps, classes, alphabet)

        assertEquals("你好你好 A", result.text)
        assertEquals((0.9f + 0.8f + 0.9f + 0.8f + 0.7f + 0.6f) / 6f, result.confidence, 0.0001f)
        assertTrue(result.confidence in 0f..1f)
    }

    @Test
    fun ctcDecodeAllBlankProducesEmptyTextAndZeroConfidence() {
        val alphabet = listOf("", "你", "好")
        val probs = FloatArray(3 * alphabet.size)
        for (step in 0 until 3) probs[step * alphabet.size] = 0.99f
        val result = CtcDecoder.decode(FloatBuffer.wrap(probs), 3, alphabet.size, alphabet)
        assertEquals("", result.text)
        assertEquals(0f, result.confidence, 0f)
    }

    @Test
    fun ctcFloatBufferOverloadMatchesArrayOverload() {
        val alphabet = listOf("", "中", "文")
        val steps = 3
        val classes = alphabet.size
        val probs = FloatArray(steps * classes)
        probs[0 * classes + 1] = 0.9f
        probs[1 * classes + 0] = 0.9f
        probs[2 * classes + 2] = 0.8f
        val arrayResult = CtcDecoder.decode(probs, steps, classes, alphabet)
        val bufferResult = CtcDecoder.decode(FloatBuffer.wrap(probs), steps, classes, alphabet)
        assertEquals("中文", arrayResult.text)
        assertEquals(arrayResult, bufferResult)
    }

    @Test
    fun dbnetTextBoxesAreSortedTopToBottomAndLeftToRight() {
        val rightTop = line("右", left = 0.58f, top = 0.104f, right = 0.7f, bottom = 0.13f)
        val leftTop = line("左", left = 0.08f, top = 0.10f, right = 0.24f, bottom = 0.128f)
        val rightSecond = line("二右", left = 0.42f, top = 0.205f, right = 0.61f, bottom = 0.232f)
        val leftSecond = line("二左", left = 0.09f, top = 0.21f, right = 0.28f, bottom = 0.236f)

        val sorted = OcrReadingOrder.sort(listOf(rightSecond, rightTop, leftSecond, leftTop))

        assertEquals(listOf("左", "右", "二左", "二右"), sorted.map { it.text })
    }

    @Test
    fun readingOrderKeepsSeparateRowsWhenVerticalGapExceedsTolerance() {
        val upper = line("上", left = 0.1f, top = 0.1f, right = 0.3f, bottom = 0.12f)
        val lower = line("下", left = 0.1f, top = 0.14f, right = 0.3f, bottom = 0.16f)
        val sorted = OcrReadingOrder.sort(listOf(lower, upper))
        assertEquals(listOf("上", "下"), sorted.map { it.text })
    }

    @Test
    fun ocrBoxFromPointsClampsToPageAndDerivesBounds() {
        val box = OcrBox.fromPoints(
            listOf(
                NormalizedPoint(0.2f, 0.3f),
                NormalizedPoint(1.2f, 0.3f),
                NormalizedPoint(0.8f, -0.1f),
                NormalizedPoint(0.2f, 0.6f),
            ),
        )
        assertEquals(0.2f, box.left, 0f)
        assertEquals(0f, box.top, 0f)
        assertEquals(1f, box.right, 0f)
        assertEquals(0.6f, box.bottom, 0f)
        assertFalse(box.width <= 0f)
        assertTrue(box.centerX in 0f..1f)
    }

    private fun line(
        text: String,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
    ): OcrLine = OcrLine(
        text = text,
        confidence = 0.99f,
        box = OcrBox(left, top, right, bottom),
    )
}
