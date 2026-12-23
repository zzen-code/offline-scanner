package com.offlinescanner.app.data

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelsTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun metadataRoundTripKeepsPageOrderFilterCornersAndRawFile() {
        val rawPage = PageMeta(
            id = "page-a",
            rawFile = rawFileName(1),
            width = 3000,
            height = 4000,
            source = PageSource.CAMERA,
            addedAt = 1_000L,
        )
        val processedPage = PageMeta(
            id = "page-b",
            rawFile = rawFileName(2),
            processedFile = processedFileName(2),
            filter = FilterType.BLACK_WHITE,
            corners = listOf(
                NormalizedPoint(0.1f, 0.2f),
                NormalizedPoint(0.9f, 0.21f),
                NormalizedPoint(0.88f, 0.95f),
                NormalizedPoint(0.12f, 0.93f),
            ),
            ocrTextFile = ocrFileName(2),
            width = 2480,
            height = 3508,
            source = PageSource.GALLERY,
            addedAt = 2_000L,
        )
        val document = DocumentMeta(
            docId = "doc-1",
            name = "合同扫描",
            createdAt = 1_000L,
            updatedAt = 2_000L,
            pages = listOf(rawPage, processedPage),
            nextPageNumber = 3,
        )

        val encoded = json.encodeToString(document)
        val decoded = json.decodeFromString<DocumentMeta>(encoded)

        assertEquals(document, decoded)
        assertEquals(listOf("page-a", "page-b"), decoded.pages.map { it.id })
        assertEquals(FilterType.ORIGINAL, decoded.pages[0].filter)
        assertEquals(FilterType.BLACK_WHITE, decoded.pages[1].filter)
        assertEquals(0.1f, decoded.pages[1].corners[0].x, 0.0001f)
        assertEquals(ProcessedCornerOrder, decoded.pages[1].corners)
        assertTrue(encoded.contains("\"processedFile\":\"page_2_processed.jpg\""))
        assertTrue(encoded.contains("\"ocrTextFile\":\"page_2_ocr.txt\""))
        assertTrue(encoded.contains("\"nextPageNumber\":3"))
    }

    @Test
    fun missingOptionalFieldsFallBackToStageOneDefaults() {
        val legacy = """
            {
              "docId": "doc-legacy",
              "name": "旧元数据",
              "createdAt": 10,
              "updatedAt": 20,
              "pages": [
                {"id": "p1", "rawFile": "page_1_raw.jpg", "width": 100, "height": 200}
              ]
            }
        """.trimIndent()

        val decoded = json.decodeFromString<DocumentMeta>(legacy)

        assertEquals(1, decoded.schemaVersion)
        assertEquals(1, decoded.nextPageNumber)
        val page = decoded.pages.single()
        assertEquals(FilterType.ORIGINAL, page.filter)
        assertEquals(PageSource.CAMERA, page.source)
        assertEquals(4, page.corners.size)
        assertEquals(NormalizedPoint(0f, 0f), page.corners[0])
        assertEquals(NormalizedPoint(1f, 0f), page.corners[1])
        assertEquals(NormalizedPoint(1f, 1f), page.corners[2])
        assertEquals(NormalizedPoint(0f, 1f), page.corners[3])
        // 阶段一/二旧数据没有 OCR 字段，必须继续可读且视为未识别。
        assertNull(page.ocrTextFile)
        assertNull(page.processedFile)
    }

    @Test
    fun legacyMetadataWithOcrTextFieldStillLoads() {
        val legacyWithOcr = """
            {
              "schemaVersion": 1,
              "docId": "doc-ocr",
              "name": "阶段二OCR预留",
              "createdAt": 10,
              "updatedAt": 20,
              "nextPageNumber": 2,
              "pages": [
                {
                  "id": "p1",
                  "rawFile": "page_1_raw.jpg",
                  "processedFile": "page_1_processed.jpg",
                  "filter": "ENHANCE",
                  "ocrTextFile": "page_1_ocr.txt",
                  "width": 100,
                  "height": 200,
                  "source": "GALLERY",
                  "addedAt": 15
                }
              ]
            }
        """.trimIndent()

        val decoded = json.decodeFromString<DocumentMeta>(legacyWithOcr)

        val page = decoded.pages.single()
        assertEquals("page_1_ocr.txt", page.ocrTextFile)
        assertEquals(FilterType.ENHANCE, page.filter)
        assertEquals(PageSource.GALLERY, page.source)
        assertEquals("page_1_ocr.json", ocrJsonFileName(1))
    }

    @Test
    fun importSummaryDistinguishesFullPartialAndFailedImports() {
        assertEquals("已导入 3 页", ImportOutcome(null, 3, 0, emptyList()).summaryMessage())
        assertEquals(
            "已导入 2 页，1 张失败",
            ImportOutcome(null, 2, 1, listOf("第 2/3 张：解码失败")).summaryMessage(),
        )
        assertEquals(
            "导入失败：第 1/1 张：不支持的图片",
            ImportOutcome(null, 0, 1, listOf("第 1/1 张：不支持的图片")).summaryMessage(),
        )
    }

    @Test
    fun outputFileNamesMatchFixedLayout() {
        assertEquals("page_7_raw.jpg", rawFileName(7))
        assertEquals("page_7_processed.jpg", processedFileName(7))
        assertEquals("page_7_ocr.txt", ocrFileName(7))
        assertEquals("page_7_ocr.json", ocrJsonFileName(7))
        assertEquals("export_doc-1.pdf", exportPdfFileName("doc-1"))
    }

    private companion object {
        val ProcessedCornerOrder = listOf(
            NormalizedPoint(0.1f, 0.2f),
            NormalizedPoint(0.9f, 0.21f),
            NormalizedPoint(0.88f, 0.95f),
            NormalizedPoint(0.12f, 0.93f),
        )
    }
}
