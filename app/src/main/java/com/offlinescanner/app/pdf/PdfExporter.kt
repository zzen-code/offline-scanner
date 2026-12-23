package com.offlinescanner.app.pdf

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.offlinescanner.app.ocr.OcrPageResult
import com.offlinescanner.app.ocr.OcrReadingOrder
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import com.tom_roush.pdfbox.util.Matrix
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.max

data class PdfPageInput(
    val imageFile: File,
    val ocr: OcrPageResult?,
)

data class PdfExportResult(
    val file: File,
    val pageCount: Int,
    val searchablePageCount: Int,
    val ocrLineCount: Int,
    val durationMs: Long,
    val fileBytes: Long,
    val embeddedImageBytes: Long,
    val fontFileName: String,
    val fontEmbeddedAsSubset: Boolean,
)

/**
 * 真·双层可搜索 PDF（PDFBox-Android）。
 *
 * - 底图：每页按 JPEG 质量 90 编码，再由 [JPEGFactory] 以 DCTDecode 原样嵌入，避免原生
 *   PdfDocument 的二次压缩与国产 ROM 画质下降。
 * - 文字层：对带 OCR JSON 的页面，用 PDF 文本渲染模式 `3 Tr`（[RenderingMode.NEITHER]）
 *   在对应归一化坐标处写入不可见文字。字体使用 [DroidSansFallbackFull] 的 PDF Type0/CID
 *   子集（PDFBox 在 save 时自动子集化并写入 ToUnicode CMap），中文可搜索、可选中复制。
 * - 未 OCR 页面仍输出纯图片页，不阻塞整份 PDF。
 *
 * 不再使用 Android 原生 PdfDocument 的透明 drawText 凑数。
 */
object PdfExporter {

    const val EMBED_JPEG_QUALITY = 90
    const val PAGE_LONG_SIDE_POINTS = 842.0
    const val FONT_SUBSET_ENABLED = true
    private const val MAIN_MEMORY_BYTES = 16L * 1024L * 1024L
    private const val MAX_HORIZONTAL_SCALE_PERCENT = 1000f

    fun export(
        pages: List<PdfPageInput>,
        outputFile: File,
        fontFile: File,
        tempDir: File,
    ): PdfExportResult {
        if (pages.isEmpty()) throw IOException("文档没有可导出的页面")
        if (!fontFile.isFile || fontFile.length() == 0L) throw IOException("PDF 中文字体文件缺失")
        if (!tempDir.exists() && !tempDir.mkdirs()) throw IOException("无法创建 PDF 临时目录")

        val startNs = System.nanoTime()
        val outputDir = outputFile.parentFile ?: throw IOException("PDF 输出目录无效")
        if (!outputDir.exists() && !outputDir.mkdirs()) throw IOException("无法创建 PDF 输出目录")
        val part = File(outputDir, outputFile.name + ".part")
        part.delete()

        var document: PDDocument? = null
        var embeddedImageBytes = 0L
        var searchablePages = 0
        var ocrLineCount = 0
        var fontFileUsed = ""
        val glyphCache = HashMap<Int, Boolean>()
        try {
            val settings = MemoryUsageSetting.setupMixed(MAIN_MEMORY_BYTES).setTempDir(tempDir)
            val doc = PDDocument(settings)
            document = doc

            val hasAnyOcr = pages.any { page -> page.ocr?.lines?.isNotEmpty() == true }
            val font: PDType0Font? = if (hasAnyOcr) {
                // embedSubset=true：PDFBox 只嵌入实际用到的字形，并生成 ToUnicode CMap。
                FileInputStream(fontFile).use { input ->
                    PDType0Font.load(doc, input, FONT_SUBSET_ENABLED)
                }.also {
                    fontFileUsed = fontFile.name
                }
            } else {
                null
            }

            pages.forEachIndexed { index, input ->
                val pageNo = index + 1
                if (!input.imageFile.isFile || input.imageFile.length() == 0L) {
                    throw IOException("第 $pageNo 页图片文件缺失")
                }
                val bitmap = try {
                    BitmapFactory.decodeFile(
                        input.imageFile.absolutePath,
                        BitmapFactory.Options().apply {
                            inPreferredConfig = Bitmap.Config.ARGB_8888
                            inScaled = false
                        },
                    )
                } catch (oom: OutOfMemoryError) {
                    throw IOException("第 $pageNo 页图片过大，内存不足", oom)
                } ?: throw IOException("第 $pageNo 页图片无法解码")
                val jpegBytes: ByteArray
                val pixelWidth: Int
                val pixelHeight: Int
                try {
                    pixelWidth = bitmap.width
                    pixelHeight = bitmap.height
                    if (pixelWidth <= 0 || pixelHeight <= 0) throw IOException("第 $pageNo 页图片尺寸无效")
                    jpegBytes = ByteArrayOutputStream().use { stream ->
                        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, EMBED_JPEG_QUALITY, stream)) {
                            throw IOException("第 $pageNo 页 JPEG 编码失败")
                        }
                        stream.toByteArray()
                    }
                } finally {
                    bitmap.recycle()
                }
                if (jpegBytes.isEmpty()) throw IOException("第 $pageNo 页 JPEG 编码为空")

                val scale = PAGE_LONG_SIDE_POINTS / max(pixelWidth, pixelHeight).toDouble()
                val pageWidth = (pixelWidth * scale).toFloat()
                val pageHeight = (pixelHeight * scale).toFloat()
                val page = PDPage(PDRectangle(0f, 0f, pageWidth, pageHeight))
                doc.addPage(page)
                val image: PDImageXObject = JPEGFactory.createFromByteArray(doc, jpegBytes)
                embeddedImageBytes += jpegBytes.size

                val lines = input.ocr?.lines
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { OcrReadingOrder.sort(it) }
                var embeddedLines = 0
                PDPageContentStream(doc, page).use { content ->
                    // 图片铺满整页，保持原始宽高比（页尺寸已按同比例计算）。
                    content.drawImage(image, 0f, 0f, pageWidth, pageHeight)
                    if (font != null && lines != null) {
                        content.beginText()
                        content.setFont(font, 12f)
                        // PDF 3 Tr：文字既不着色也不描边，视觉上不可见，但可搜索/选中。
                        content.setRenderingMode(RenderingMode.NEITHER)
                        for (line in lines) {
                            val text = sanitizeForFont(font, line.text, glyphCache)
                            if (text.isBlank()) continue
                            val placement = PdfTextLayout.placement(line.box, pageWidth, pageHeight)
                            if (placement.targetWidth <= 0f || placement.targetHeight <= 0f) continue
                            val naturalWidth = try {
                                font.getStringWidth(text) / 1000f * placement.fontSize
                            } catch (_: IllegalArgumentException) {
                                continue
                            }
                            if (naturalWidth <= 0f) continue
                            val scalePercent = PdfTextLayout.horizontalScalePercent(
                                naturalWidth,
                                placement.targetWidth,
                            ).coerceAtMost(MAX_HORIZONTAL_SCALE_PERCENT)
                            content.setFont(font, placement.fontSize)
                            content.setTextMatrix(
                                Matrix.getTranslateInstance(placement.x, placement.baselineY),
                            )
                            content.setHorizontalScaling(scalePercent)
                            content.showText(text)
                            embeddedLines++
                        }
                        content.endText()
                    }
                }
                if (embeddedLines > 0) {
                    searchablePages++
                    ocrLineCount += embeddedLines
                }
            }

            FileOutputStream(part).use { out ->
                doc.save(out)
                out.flush()
                out.fd.sync()
            }
            doc.close()
            document = null
            moveAtomically(part, outputFile)
            return PdfExportResult(
                file = outputFile,
                pageCount = pages.size,
                searchablePageCount = searchablePages,
                ocrLineCount = ocrLineCount,
                durationMs = (System.nanoTime() - startNs) / 1_000_000L,
                fileBytes = outputFile.length(),
                embeddedImageBytes = embeddedImageBytes,
                fontFileName = fontFileUsed,
                fontEmbeddedAsSubset = fontFileUsed.isNotEmpty() && FONT_SUBSET_ENABLED,
            )
        } catch (t: Throwable) {
            runCatching { document?.close() }
            part.delete()
            if (t is IOException) throw t
            if (t is OutOfMemoryError) throw IOException("导出 PDF 时内存不足，请减少页数后重试", t)
            throw IOException("导出 PDF 失败：${t.message ?: t.javaClass.simpleName}", t)
        } finally {
            runCatching { document?.close() }
            part.delete()
        }
    }

    private fun sanitizeForFont(
        font: PDType0Font,
        text: String,
        glyphCache: MutableMap<Int, Boolean>,
    ): String {
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val codePoint = text.codePointAt(i)
            i += Character.charCount(codePoint)
            when {
                codePoint == '\n'.code || codePoint == '\r'.code || codePoint == '\t'.code ||
                    Character.isWhitespace(codePoint) || Character.isISOControl(codePoint) -> {
                    out.append(' ')
                }

                supportGlyph(font, codePoint, glyphCache) -> out.appendCodePoint(codePoint)
                else -> out.append('?')
            }
        }
        return out.toString().trim()
    }

    private fun supportGlyph(
        font: PDType0Font,
        codePoint: Int,
        glyphCache: MutableMap<Int, Boolean>,
    ): Boolean = glyphCache.getOrPut(codePoint) {
        try {
            font.hasGlyph(codePoint)
        } catch (_: Throwable) {
            false
        }
    }

    private fun moveAtomically(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
