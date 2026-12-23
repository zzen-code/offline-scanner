package com.offlinescanner.app.data

import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** 页面滤镜类型，阶段二实现具体像素算法；先固定枚举与 JSON 取值，避免后续返工。 */
@Serializable
enum class FilterType {
    ORIGINAL,
    ENHANCE,
    BLACK_WHITE,
}

@Serializable
enum class PageSource {
    CAMERA,
    GALLERY,
}

@Serializable
data class NormalizedPoint(
    val x: Float,
    val y: Float,
)

/** 归一化角点固定顺序：左上、右上、右下、左下。 */
fun defaultPageCorners(): List<NormalizedPoint> = listOf(
    NormalizedPoint(0f, 0f),
    NormalizedPoint(1f, 0f),
    NormalizedPoint(1f, 1f),
    NormalizedPoint(0f, 1f),
)

@Serializable
data class PageMeta(
    val id: String,
    val rawFile: String,
    val processedFile: String? = null,
    val filter: FilterType = FilterType.ORIGINAL,
    val corners: List<NormalizedPoint> = defaultPageCorners(),
    val ocrTextFile: String? = null,
    val width: Int = 0,
    val height: Int = 0,
    val source: PageSource = PageSource.CAMERA,
    val addedAt: Long = 0L,
)

@Serializable
data class DocumentMeta(
    val schemaVersion: Int = 1,
    val docId: String,
    val name: String,
    val createdAt: Long,
    val updatedAt: Long,
    /** 页面顺序即展示/导出顺序。 */
    val pages: List<PageMeta> = emptyList(),
    /** 页面文件名使用单调递增编号，删除页面后不重排，避免文件覆盖与元数据错位。 */
    val nextPageNumber: Int = 1,
)

data class ImportOutcome(
    val document: DocumentMeta?,
    val addedPages: Int,
    val failedImages: Int,
    val failures: List<String>,
) {
    fun summaryMessage(): String = when {
        addedPages > 0 && failedImages == 0 -> "已导入 $addedPages 页"
        addedPages > 0 -> "已导入 $addedPages 页，$failedImages 张失败"
        failedImages > 0 -> "导入失败：${failures.firstOrNull() ?: "无法读取图片"}"
        else -> "没有可导入的图片"
    }
}

const val METADATA_FILE = "metadata.json"
const val SCANS_DIR_NAME = "scans"
const val MAX_IMPORT_IMAGES = 20
const val RAW_JPEG_QUALITY = 95

fun rawFileName(pageNumber: Int): String = "page_${pageNumber}_raw.jpg"

fun processedFileName(pageNumber: Int): String = "page_${pageNumber}_processed.jpg"

fun ocrFileName(pageNumber: Int): String = "page_${pageNumber}_ocr.txt"

fun ocrJsonFileName(pageNumber: Int): String = "page_${pageNumber}_ocr.json"

fun exportPdfFileName(docId: String): String = "export_${docId}.pdf"

private val RAW_FILE_NAME_REGEX = Regex("^page_(\\d+)_raw\\.jpg$")

fun pageNumberFromRawFileName(rawFile: String): Int? =
    RAW_FILE_NAME_REGEX.matchEntire(rawFile)?.groupValues?.getOrNull(1)?.toIntOrNull()

fun processedFileNameFor(rawFile: String): String? =
    pageNumberFromRawFileName(rawFile)?.let(::processedFileName)

fun FilterType.displayName(): String = when (this) {
    FilterType.ORIGINAL -> "原图"
    FilterType.ENHANCE -> "增亮增强"
    FilterType.BLACK_WHITE -> "黑白文档"
}

fun PageSource.displayName(): String = when (this) {
    PageSource.CAMERA -> "相机"
    PageSource.GALLERY -> "相册"
}

private val DOCUMENT_NAME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

fun defaultDocumentName(timestamp: Long): String {
    val local = LocalDateTime.ofInstant(Instant.ofEpochMilli(timestamp), ZoneId.systemDefault())
    return "扫描件 ${local.format(DOCUMENT_NAME_FORMATTER)}"
}
