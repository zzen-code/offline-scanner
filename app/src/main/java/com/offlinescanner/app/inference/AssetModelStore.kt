package com.offlinescanner.app.inference

import android.content.Context
import com.offlinescanner.app.debug.DiagnosticsLog
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

data class BundledModelSpec(
    val displayName: String,
    val assetPath: String,
    val relativePath: String,
    val sha256: String,
    val sizeBytes: Long,
)

/**
 * APK 资产中随包分发的真实模型/字体清单。
 *
 * SHA-256 在构建前从上游发布物核对，运行时首次解压后再次校验，避免把损坏、
 * 截断或被替换成空壳的模型文件送进推理引擎。
 */
object BundledModels {
    val OcrDet = BundledModelSpec(
        displayName = "PP-OCRv4 det mobile",
        assetPath = "models/ocr/ch_PP-OCRv4_det_mobile.onnx",
        relativePath = "ocr/ch_PP-OCRv4_det_mobile.onnx",
        sha256 = "d2a7720d45a54257208b1e13e36a8479894cb74155a5efe29462512d42f49da9",
        sizeBytes = 4_745_517L,
    )

    val OcrRec = BundledModelSpec(
        displayName = "PP-OCRv4 rec mobile",
        assetPath = "models/ocr/ch_PP-OCRv4_rec_mobile.onnx",
        relativePath = "ocr/ch_PP-OCRv4_rec_mobile.onnx",
        sha256 = "48fc40f24f6d2a207a2b1091d3437eb3cc3eb6b676dc3ef9c37384005483683b",
        sizeBytes = 10_857_958L,
    )

    val OcrDict = BundledModelSpec(
        displayName = "PP-OCRv4 中文字典",
        assetPath = "models/ocr/ppocr_keys_v1.txt",
        relativePath = "ocr/ppocr_keys_v1.txt",
        sha256 = "a1c84d9bdb9ab29043c58896224d32941783eb821629618416dcb08f12886492",
        sizeBytes = 26_250L,
    )

    val EdgeSegmenter = BundledModelSpec(
        displayName = "U2-Netp 显著性分割",
        assetPath = "models/edge/u2netp.onnx",
        relativePath = "edge/u2netp.onnx",
        sha256 = "309c8469258dda742793dce0ebea8e6dd393174f89934733ecc8b14c76f4ddd8",
        sizeBytes = 4_574_861L,
    )

    val PdfFont = BundledModelSpec(
        displayName = "DroidSansFallbackFull",
        assetPath = "fonts/DroidSansFallbackFull.ttf",
        relativePath = "fonts/DroidSansFallbackFull.ttf",
        sha256 = "97320619b0f1ce4a7cda74cf064a0ce44ef3091287bc42755597e177cccf94c2",
        sizeBytes = 4_529_044L,
    )
}

/**
 * 将 APK assets 中的模型/字体复制到应用私有目录，供 ONNX Runtime 以文件路径创建 session。
 * 复制采用 .part + fsync + 原子替换，并在完成后校验大小与 SHA-256。
 */
class AssetModelStore(
    context: Context,
    private val diagnostics: DiagnosticsLog,
) {
    private val appContext = context.applicationContext
    private val root = File(appContext.filesDir, "models")

    @Synchronized
    fun ensure(spec: BundledModelSpec): File {
        val target = File(root, spec.relativePath)
        if (target.isFile && target.length() == spec.sizeBytes && sha256(target) == spec.sha256) {
            return target
        }
        if (target.exists()) {
            diagnostics.warn("Model", "本地模型校验失败，重新从 APK 解包：${spec.displayName}")
            if (!target.delete()) {
                throw IOException("无法删除损坏的模型文件：${target.name}")
            }
        }

        val parent = target.parentFile ?: throw IOException("模型输出目录无效")
        if (!parent.exists() && !parent.mkdirs()) throw IOException("无法创建模型目录")
        val part = File(parent, target.name + ".part")
        part.delete()
        val startNs = System.nanoTime()
        try {
            appContext.assets.open(spec.assetPath).use { input ->
                FileOutputStream(part).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                    output.fd.sync()
                }
            }
            if (part.length() != spec.sizeBytes) {
                throw IOException("模型解包大小不符：${part.length()} != ${spec.sizeBytes}")
            }
            val digest = sha256(part)
            if (digest != spec.sha256) {
                throw IOException("模型 SHA-256 校验失败：$digest")
            }
            moveAtomically(part, target)
            diagnostics.info(
                "Model",
                "模型已解包并校验：${spec.displayName}，${spec.sizeBytes} 字节，" +
                    "SHA-256 ${spec.sha256.take(16)}…，耗时 ${(System.nanoTime() - startNs) / 1_000_000L} ms",
            )
            return target
        } catch (t: Throwable) {
            part.delete()
            if (t is IOException) throw t
            throw IOException("模型解包失败：${spec.displayName}：${t.message ?: "未知错误"}", t)
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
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
