package com.offlinescanner.app.ocr

import com.offlinescanner.app.data.NormalizedPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrModelsTest {

    @Test
    fun ocrPageJsonRoundTripKeepsCoordinatesTextAndConfidence() {
        val result = OcrPageResult(
            sourceFile = "page_2_processed.jpg",
            sourceWidth = 2480,
            sourceHeight = 3508,
            sourceModifiedMs = 1_800_000_000_123L,
            sourceBytes = 567_890L,
            recognizedAt = 1_800_000_000_000L,
            lines = listOf(
                OcrLine(
                    text = "离线识别测试",
                    confidence = 0.98765f,
                    box = OcrBox(0.12f, 0.2f, 0.68f, 0.23f),
                    points = listOf(
                        NormalizedPoint(0.12f, 0.2f),
                        NormalizedPoint(0.68f, 0.2f),
                        NormalizedPoint(0.68f, 0.23f),
                        NormalizedPoint(0.12f, 0.23f),
                    ),
                ),
                OcrLine(
                    text = "第二行",
                    confidence = 0.91f,
                    box = OcrBox(0.1f, 0.3f, 0.5f, 0.33f),
                    points = emptyList(),
                ),
            ),
            fullText = "离线识别测试\n第二行",
        )

        val encoded = OcrCodec.encode(result)
        val decoded = OcrCodec.decode(encoded)

        assertEquals(result, decoded)
        assertEquals(2, decoded.lines.size)
        assertEquals(0.98765f, decoded.lines[0].confidence, 0f)
        assertEquals(0.12f, decoded.lines[0].box.left, 0f)
        assertEquals(1_800_000_000_123L, decoded.sourceModifiedMs)
        assertEquals(567_890L, decoded.sourceBytes)
        assertEquals("离线识别测试\n第二行", decoded.fullText)
        assertEquals("page_2_processed.jpg", decoded.sourceFile)
        assertEquals(1, decoded.schemaVersion)
        assertTrue(encoded.contains("page_2_processed.jpg"))
    }

    @Test
    fun unknownJsonFieldsAreIgnoredForForwardCompatibility() {
        val json = """
            {
              "schemaVersion": 1,
              "sourceFile": "page_1_raw.jpg",
              "sourceWidth": 1000,
              "sourceHeight": 1400,
              "recognizedAt": 1,
              "fullText": "你好",
              "futureOptionalField": "ignored",
              "lines": [
                {
                  "text": "你好",
                  "confidence": 0.9,
                  "box": {"left": 0.1, "top": 0.2, "right": 0.3, "bottom": 0.25},
                  "points": [],
                  "lineIndex": 7
                }
              ]
            }
        """.trimIndent()
        val decoded = OcrCodec.decode(json)
        assertEquals("你好", decoded.fullText)
        assertEquals(1, decoded.lines.size)
        assertEquals("你好", decoded.lines.single().text)
    }
}
