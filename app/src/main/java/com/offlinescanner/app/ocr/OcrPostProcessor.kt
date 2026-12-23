package com.offlinescanner.app.ocr

import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class CtcResult(
    val text: String,
    val confidence: Float,
)

/**
 * 纯 Kotlin CTC 贪心解码，可直接在 JVM 单元测试中验证。
 *
 * 约定 alphabet[0] 为 blank；PP-OCR 字典的非空字符依次排在后面，最后追加一个空格 token。
 * 输入为识别模型 softmax 输出，按 [steps, classes] 行优先排列。
 */
object CtcDecoder {
    private const val BLANK_INDEX = 0

    fun decode(
        probabilities: FloatArray,
        steps: Int,
        classes: Int,
        alphabet: List<String>,
    ): CtcResult {
        if (steps <= 0 || classes <= 0) return CtcResult("", 0f)
        require(probabilities.size >= steps * classes) {
            "概率数组长度不足：${probabilities.size} < ${steps * classes}"
        }
        return decodeInternal(steps, classes, alphabet) { index -> probabilities[index] }
    }

    /** 直接读取 ONNX Runtime 的 FloatBuffer，避免为每行复制数 MB 的输出。 */
    fun decode(
        probabilities: FloatBuffer,
        steps: Int,
        classes: Int,
        alphabet: List<String>,
    ): CtcResult {
        if (steps <= 0 || classes <= 0) return CtcResult("", 0f)
        require(probabilities.limit() >= steps * classes) {
            "概率缓冲区长度不足：${probabilities.limit()} < ${steps * classes}"
        }
        return decodeInternal(steps, classes, alphabet) { index -> probabilities.get(index) }
    }

    private inline fun decodeInternal(
        steps: Int,
        classes: Int,
        alphabet: List<String>,
        valueAt: (Int) -> Float,
    ): CtcResult {
        val text = StringBuilder()
        var scoreSum = 0f
        var emitted = 0
        var previous = -1
        var offset = 0
        for (step in 0 until steps) {
            var bestClass = 0
            var bestScore = Float.NEGATIVE_INFINITY
            for (c in 0 until classes) {
                val value = valueAt(offset + c)
                if (value > bestScore) {
                    bestScore = value
                    bestClass = c
                }
            }
            offset += classes

            if (bestClass == previous) continue
            previous = bestClass
            if (bestClass == BLANK_INDEX) continue
            val token = alphabet.getOrNull(bestClass)
            if (token.isNullOrEmpty()) continue
            text.append(token)
            scoreSum += bestScore
            emitted++
        }
        val confidence = if (emitted > 0) scoreSum / emitted else 0f
        return CtcResult(text.toString(), confidence.coerceIn(0f, 1f))
    }
}

/**
 * 文本框阅读顺序：
 * 先按文本框中心 y 分行（同行容差取两框较短高度的 55%，至少 0.004），
 * 行内按 left 从左到右，行间按 y 从上到下。
 *
 * 这个顺序既用于拼接纯文本，也用于双层 PDF 的不可见文字层，保证复制/搜索顺序自然。
 */
object OcrReadingOrder {

    fun sort(lines: List<OcrLine>): List<OcrLine> {
        if (lines.size <= 1) return lines
        val byVertical = lines.sortedWith(
            compareBy<OcrLine> { it.box.centerY }
                .thenBy { it.box.left }
                .thenBy { it.box.top },
        )
        val rows = mutableListOf<Row>()
        for (line in byVertical) {
            val row = rows.lastOrNull()
            val lineHeight = line.box.height.coerceAtLeast(0.004f)
            if (row != null) {
                val rowHeight = row.meanHeight.coerceAtLeast(0.004f)
                val tolerance = max(0.004f, min(lineHeight, rowHeight) * 0.55f)
                if (abs(line.box.centerY - row.meanCenterY) <= tolerance) {
                    row.add(line)
                    continue
                }
            }
            rows += Row(line)
        }
        return rows.flatMap { row ->
            row.lines.sortedWith(
                compareBy<OcrLine> { it.box.left }
                    .thenBy { it.box.top }
                    .thenBy { it.text },
            )
        }
    }

    private class Row(first: OcrLine) {
        val lines = mutableListOf(first)
        var sumCenterY = first.box.centerY
        var sumHeight = first.box.height.coerceAtLeast(0.004f)
            private set

        val meanCenterY: Float get() = sumCenterY / lines.size
        val meanHeight: Float get() = sumHeight / lines.size

        fun add(line: OcrLine) {
            lines += line
            sumCenterY += line.box.centerY
            sumHeight += line.box.height.coerceAtLeast(0.004f)
        }
    }
}
