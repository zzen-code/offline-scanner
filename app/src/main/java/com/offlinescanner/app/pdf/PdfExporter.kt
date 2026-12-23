package com.offlinescanner.app.pdf

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.max
import kotlin.math.roundToInt

data class PdfExportResult(
    val file: File,
    val pageCount: Int,
    val durationMs: Long,
    val fileBytes: Long,
    val totalBitmapBytes: Long,
)

/**
 * 使用 Android 原生 PdfDocument 导出多页高清 PDF。
 *
 * - 每页先按 JPEG 质量 90 预编码（全局质量常量在 85～92 区间），再交给 PdfDocument 绘制；
 *   不同 Android 版本的 PdfDocument 内部可能再次编码，因此这里控制的是进入文档管线的嵌入图质量。
 * - 每页的长边为 842pt（A4 长边），短边按该页图片宽高比计算，画面等比铺满整页，无额外留边或拉伸。
 * - 一次只在内存中保留一页图片，完成后立刻 recycle。
 */
object PdfExporter {

    const val EMBED_JPEG_QUALITY = 90
    private const val PAGE_LONG_SIDE_POINTS = 842.0

    fun export(pageFiles: List<File>, outputFile: File): PdfExportResult {
        if (pageFiles.isEmpty()) throw IOException("文档没有可导出的页面")
        val startNs = System.nanoTime()
        val outputDir = outputFile.parentFile ?: throw IOException("PDF 输出目录无效")
        if (!outputDir.exists() && !outputDir.mkdirs()) throw IOException("无法创建 PDF 输出目录")
        val part = File(outputDir, outputFile.name + ".part")
        part.delete()

        var pdf: PdfDocument? = null
        var totalBitmapBytes = 0L
        try {
            val document = PdfDocument()
            pdf = document
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

            pageFiles.forEachIndexed { index, pageFile ->
                val pageNo = index + 1
                if (!pageFile.isFile || pageFile.length() == 0L) {
                    throw IOException("第 $pageNo 页图片文件缺失")
                }

                val original = try {
                    BitmapFactory.decodeFile(
                        pageFile.absolutePath,
                        BitmapFactory.Options().apply {
                            inPreferredConfig = Bitmap.Config.ARGB_8888
                            inScaled = false
                        },
                    )
                } catch (oom: OutOfMemoryError) {
                    throw IOException("第 $pageNo 页图片过大，内存不足", oom)
                } ?: throw IOException("第 $pageNo 页图片无法解码")

                try {
                    // 控制进入 PdfDocument 的图像为 JPEG 85～92 质量；使用内存字节流，不写额外文件。
                    val jpegBytes = ByteArrayOutputStream().use { stream ->
                        if (!original.compress(Bitmap.CompressFormat.JPEG, EMBED_JPEG_QUALITY, stream)) {
                            throw IOException("第 $pageNo 页 JPEG 预编码失败")
                        }
                        stream.toByteArray()
                    }
                    val embedded = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size)
                        ?: throw IOException("第 $pageNo 页 JPEG 预编码解码失败")
                    try {
                        val imageWidth = embedded.width
                        val imageHeight = embedded.height
                        val scale = PAGE_LONG_SIDE_POINTS / max(imageWidth, imageHeight).toDouble()
                        val pageWidth = (imageWidth * scale).roundToInt().coerceAtLeast(1)
                        val pageHeight = (imageHeight * scale).roundToInt().coerceAtLeast(1)

                        val pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNo).create()
                        val page = document.startPage(pageInfo)
                        try {
                            page.canvas.drawBitmap(
                                embedded,
                                null,
                                RectF(0f, 0f, pageWidth.toFloat(), pageHeight.toFloat()),
                                paint,
                            )
                        } finally {
                            document.finishPage(page)
                        }
                        totalBitmapBytes += imageWidth.toLong() * imageHeight.toLong() * 4L
                    } finally {
                        embedded.recycle()
                    }
                } finally {
                    original.recycle()
                }
            }

            FileOutputStream(part).use { out ->
                document.writeTo(out)
                out.flush()
                out.fd.sync()
            }
            document.close()
            pdf = null
            moveAtomically(part, outputFile)

            return PdfExportResult(
                file = outputFile,
                pageCount = pageFiles.size,
                durationMs = (System.nanoTime() - startNs) / 1_000_000L,
                fileBytes = outputFile.length(),
                totalBitmapBytes = totalBitmapBytes,
            )
        } catch (t: Throwable) {
            part.delete()
            if (t is IOException) throw t
            if (t is OutOfMemoryError) throw IOException("导出 PDF 时内存不足，请减少页数后重试", t)
            throw IOException("导出 PDF 失败：${t.message ?: t.javaClass.simpleName}", t)
        } finally {
            runCatching { pdf?.close() }
            part.delete()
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
