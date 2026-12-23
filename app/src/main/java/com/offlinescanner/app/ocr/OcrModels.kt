package com.offlinescanner.app.ocr

import com.offlinescanner.app.data.NormalizedPoint
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.max
import kotlin.math.min

/**
 * OCR 文本框的轴对齐归一化包围盒，坐标相对 OCR 时使用的正向页面图（左上原点）。
 * 仅用于阅读顺序、PDF 文字层映射和 JSON 兼容；不依赖 Android 类型。
 */
@Serializable
data class OcrBox(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f

    companion object {
        fun fromPoints(points: List<NormalizedPoint>): OcrBox {
            if (points.isEmpty()) return OcrBox(0f, 0f, 0f, 0f)
            val xs = points.map { it.x.coerceIn(0f, 1f) }
            val ys = points.map { it.y.coerceIn(0f, 1f) }
            return OcrBox(
                left = xs.minOrNull() ?: 0f,
                top = ys.minOrNull() ?: 0f,
                right = max(xs.maxOrNull() ?: 0f, xs.minOrNull() ?: 0f),
                bottom = max(ys.maxOrNull() ?: 0f, ys.minOrNull() ?: 0f),
            )
        }
    }
}

@Serializable
data class OcrLine(
    val text: String,
    val confidence: Float,
    val box: OcrBox,
    /** 检测四边形按顺时针 TL/TR/BR/BL 排列，归一化到 0.0～1.0。 */
    val points: List<NormalizedPoint> = emptyList(),
)

/**
 * 单页 OCR 结果，对应 filesDir/scans/{docId}/page_{n}_ocr.json。
 * metadata.json 继续只保存 ocrTextFile，不新增必需字段，保持旧文档兼容。
 */
@Serializable
data class OcrPageResult(
    val schemaVersion: Int = 1,
    val sourceFile: String,
    val sourceWidth: Int,
    val sourceHeight: Int,
    /** 识别时的源图版本，用于防止识别期间重新裁剪造成的坐标错位。0 表示旧数据未记录。 */
    val sourceModifiedMs: Long = 0L,
    val sourceBytes: Long = 0L,
    val recognizedAt: Long = 0L,
    val lines: List<OcrLine> = emptyList(),
    val fullText: String = "",
)

object OcrCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    fun encode(result: OcrPageResult): String = json.encodeToString(result)

    fun decode(text: String): OcrPageResult = json.decodeFromString(text)
}
