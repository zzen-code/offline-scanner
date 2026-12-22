package com.offlinescanner.app.cv

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

data class NormalizationResult(
    val width: Int,
    val height: Int,
    val sourceOrientation: Int,
    val reencoded: Boolean,
    val durationMs: Long,
)

/**
 * 把拍摄/相册来源的图片统一成“像素已经正向、无旋转依赖”的全分辨率 JPEG 原图。
 *
 * - 源文件本身就是方向正常的 JPEG：原样拷贝，避免二次压缩，尺寸与字节保持原始。
 * - 带旋转/镜像：按 EXIF 矩阵真实旋转像素，质量 95 重编码，并清除方向依赖。
 * - PNG/WebP/HEIC 等非 JPEG：即使方向正常也转为 JPEG；透明区域铺白底。
 * - 全程保持原始像素尺寸，不做降采样。
 */
object ImageNormalizer {

    fun normalizeToJpeg(
        sourceFile: File,
        targetFile: File,
        jpegQuality: Int = 95,
    ): NormalizationResult {
        val startNs = System.nanoTime()
        if (!sourceFile.isFile || sourceFile.length() == 0L) {
            throw IOException("图片文件为空或不存在")
        }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(sourceFile.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IOException("不支持的图片格式或图片已损坏")
        }

        val rawOrientation = runCatching {
            ExifInterface(sourceFile.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        }.getOrNull()
        val orientation = rawOrientation ?: ExifInterface.ORIENTATION_NORMAL
        val isJpeg = bounds.outMimeType.equals("image/jpeg", ignoreCase = true)
        val needsOrientation = orientation != ExifInterface.ORIENTATION_NORMAL &&
            orientation != ExifInterface.ORIENTATION_UNDEFINED
        // JPEG 的 EXIF 无法读取时也不原样拷贝，而是按默认正向重编码，避免把未知方向标记带入原图。
        val needsReencode = needsOrientation || rawOrientation == null || !isJpeg

        val targetDir = targetFile.parentFile ?: throw IOException("输出目录无效")
        if (!targetDir.exists() && !targetDir.mkdirs()) {
            throw IOException("无法创建图片输出目录")
        }
        val part = File(targetDir, targetFile.name + ".part")
        part.delete()

        try {
            val width: Int
            val height: Int

            if (!needsReencode) {
                copyWithSync(sourceFile, part)
                width = bounds.outWidth
                height = bounds.outHeight
            } else {
                val original = try {
                    BitmapFactory.decodeFile(
                        sourceFile.absolutePath,
                        BitmapFactory.Options().apply {
                            inPreferredConfig = Bitmap.Config.ARGB_8888
                            inScaled = false
                        },
                    )
                } catch (oom: OutOfMemoryError) {
                    throw IOException("图片像素过高导致内存不足，请重新拍摄或选择较小的图片", oom)
                } ?: throw IOException("图片解码失败")

                var oriented: Bitmap? = null
                var flattened: Bitmap? = null
                try {
                    val matrix = if (needsOrientation) orientationMatrix(orientation) else Matrix()
                    oriented = try {
                        Bitmap.createBitmap(original, 0, 0, original.width, original.height, matrix, true)
                    } catch (oom: OutOfMemoryError) {
                        throw IOException("图片像素过高导致内存不足，无法完成方向矫正", oom)
                    }

                    var toEncode: Bitmap = oriented ?: throw IOException("方向矫正失败")
                    if (toEncode.hasAlpha()) {
                        val whiteBitmap = try {
                            Bitmap.createBitmap(toEncode.width, toEncode.height, Bitmap.Config.ARGB_8888).also { white ->
                                Canvas(white).apply {
                                    drawColor(Color.WHITE)
                                    drawBitmap(toEncode, 0f, 0f, null)
                                }
                            }
                        } catch (oom: OutOfMemoryError) {
                            throw IOException("图片像素过高导致内存不足，无法合成白底", oom)
                        }
                        flattened = whiteBitmap
                        toEncode = whiteBitmap
                    }

                    width = toEncode.width
                    height = toEncode.height
                    FileOutputStream(part).use { out ->
                        if (!toEncode.compress(Bitmap.CompressFormat.JPEG, jpegQuality.coerceIn(1, 100), out)) {
                            throw IOException("JPEG 编码失败")
                        }
                        out.flush()
                        out.fd.sync()
                    }
                } finally {
                    if (flattened != null && !flattened.isRecycled) {
                        flattened.recycle()
                    }
                    if (oriented != null && oriented !== original && !oriented.isRecycled) {
                        oriented.recycle()
                    }
                    if (!original.isRecycled) {
                        original.recycle()
                    }
                }
            }

            moveAtomically(part, targetFile)
            return NormalizationResult(
                width = width,
                height = height,
                sourceOrientation = orientation,
                reencoded = needsReencode,
                durationMs = (System.nanoTime() - startNs) / 1_000_000L,
            )
        } catch (t: Throwable) {
            part.delete()
            if (t is IOException) throw t
            if (t is OutOfMemoryError) {
                throw IOException("图片像素过高导致内存不足，请重新拍摄或选择较小的图片", t)
            }
            throw IOException(t.message ?: "图片处理失败", t)
        }
    }

    private fun orientationMatrix(orientation: Int): Matrix = Matrix().apply {
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> postScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                postRotate(180f)
                postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                postRotate(90f)
                postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                postRotate(270f)
                postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(270f)
            else -> Unit
        }
    }

    private fun copyWithSync(source: File, target: File) {
        source.inputStream().use { input ->
            FileOutputStream(target).use { out ->
                input.copyTo(out)
                out.flush()
                out.fd.sync()
            }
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
