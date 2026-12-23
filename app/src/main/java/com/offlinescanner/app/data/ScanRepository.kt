package com.offlinescanner.app.data

import android.content.Context
import android.net.Uri
import com.offlinescanner.app.cv.DocumentGeometry
import com.offlinescanner.app.cv.ImageNormalizer
import com.offlinescanner.app.cv.PageProcessor
import com.offlinescanner.app.debug.DiagnosticsLog
import com.offlinescanner.app.inference.AssetModelStore
import com.offlinescanner.app.inference.BundledModels
import com.offlinescanner.app.ocr.OcrCodec
import com.offlinescanner.app.ocr.OcrPageResult
import com.offlinescanner.app.pdf.PdfExportResult
import com.offlinescanner.app.pdf.PdfExporter
import com.offlinescanner.app.pdf.PdfPageInput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

data class PageOcrText(
    val pageId: String,
    val displayIndex: Int,
    /** null 表示该页尚未识别或文本文件缺失。 */
    val text: String?,
)

private const val PDF_EXPORTER_MODE = "PDFBox 双层可搜索"

private sealed interface PendingInput {
    data class LocalFile(val file: File) : PendingInput
    data class ContentUri(val uri: Uri) : PendingInput
}

private const val TRASH_DIR_NAME = "trash"
private const val IMPORT_CACHE_DIR_NAME = "imports"

/**
 * 应用私有目录中的唯一数据入口。
 *
 * 目录结构：filesDir/scans/{docId}/metadata.json + page_{n}_raw.jpg + ...
 * 所有磁盘读写和图像解码都在 Dispatchers.IO 上完成，修改操作通过 Mutex 串行化。
 */
class ScanRepository(
    context: Context,
    private val diagnostics: DiagnosticsLog,
) {
    private val appContext = context.applicationContext
    private val scansRoot = File(appContext.filesDir, SCANS_DIR_NAME)
    private val trashRoot = File(appContext.filesDir, TRASH_DIR_NAME)
    private val importCacheDir = File(appContext.cacheDir, IMPORT_CACHE_DIR_NAME)
    private val modelStore = AssetModelStore(appContext, diagnostics)
    private val mutex = Mutex()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val _documents = MutableStateFlow<List<DocumentMeta>>(emptyList())
    val documents: StateFlow<List<DocumentMeta>> = _documents.asStateFlow()

    /** 从磁盘重新加载文档列表（启动时、进入详情页时调用）。 */
    suspend fun refreshDocuments() {
        withContext(Dispatchers.IO) {
            mutex.withLock {
                cleanupTrashLocked()
                _documents.value = readAllDocumentsLocked()
            }
        }
    }

    /** 相册导入：targetDocId 为 null 时新建文档，否则追加到现有文档末尾。 */
    suspend fun importFromGallery(uris: List<Uri>, targetDocId: String?): ImportOutcome {
        if (uris.isEmpty()) {
            return ImportOutcome(document = null, addedPages = 0, failedImages = 0, failures = emptyList())
        }
        return importImages(
            inputs = uris.map { PendingInput.ContentUri(it) },
            targetDocId = targetDocId,
            source = PageSource.GALLERY,
            requestedName = null,
        )
    }

    /** 相机拍照：tempFile 由 CameraX 写入，处理完成后无论成功失败都会删除。 */
    suspend fun addCameraImage(targetDocId: String?, tempFile: File): ImportOutcome =
        importImages(
            inputs = listOf(PendingInput.LocalFile(tempFile)),
            targetDocId = targetDocId,
            source = PageSource.CAMERA,
            requestedName = null,
        )

    suspend fun deletePage(docId: String, pageId: String): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = readDocumentLocked(docId) ?: return@withLock false
            val page = current.pages.firstOrNull { it.id == pageId } ?: return@withLock false
            val updated = current.copy(
                pages = current.pages.filterNot { it.id == pageId },
                updatedAt = System.currentTimeMillis(),
            )

            // 先原子更新元数据，再删文件：宁可留下无引用的文件，也不能留下指向空文件的元数据。
            persistMetadataLocked(updated)
            mergeIntoKnown(updated)

            val dir = documentDir(docId)
            val ocrJson = pageNumberFromRawFileName(page.rawFile)?.let(::ocrJsonFileName)
            listOfNotNull(page.rawFile, page.processedFile, page.ocrTextFile, ocrJson).forEach { fileName ->
                val file = resolveChild(dir, fileName)
                if (file != null && file.exists() && !file.delete()) {
                    diagnostics.warn("Document", "页面文件删除失败（将遗留为无引用文件）：${file.name}")
                }
            }
            diagnostics.info("Document", "已从文档「${current.name}」删除页面 ${page.rawFile}")
            true
        }
    }

    /** 删除整个文档：先把目录原子移入 trash，再更新列表，最后尽力清理 trash。 */
    suspend fun deleteDocument(docId: String): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val dir = documentDir(docId)
            val known = _documents.value.firstOrNull { it.docId == docId }
            if (!dir.exists()) {
                if (known != null) {
                    _documents.value = _documents.value.filterNot { it.docId == docId }
                }
                return@withLock known != null
            }
            if (!trashRoot.exists() && !trashRoot.mkdirs()) {
                throw IOException("无法创建回收目录")
            }
            val trashDir = File(trashRoot, "${docId}_${UUID.randomUUID()}")
            try {
                moveAtomically(dir, trashDir)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                throw IOException("无法删除文档目录：${t.message ?: "未知错误"}", t)
            }
            _documents.value = _documents.value.filterNot { it.docId == docId }
            diagnostics.info("Document", "已删除文档「${known?.name ?: docId}」及其全部页面文件")
            if (!trashDir.deleteRecursively()) {
                diagnostics.warn("Document", "文档已移出列表，但回收目录清理失败：${trashDir.name}")
            }
            true
        }
    }

    /**
     * 按归一化四角和滤镜处理原始全分辨率页面，生成 page_{n}_processed.jpg，
     * 并原子更新 metadata.json 中的 corners / filter / processedFile。
     * 阶段三起：裁剪/滤镜改变会清除旧 OCR 文本与坐标 JSON；完全未变时沿用成品图和 OCR。
     */
    suspend fun processPage(
        docId: String,
        pageId: String,
        corners: List<NormalizedPoint>,
        filter: FilterType,
    ): PageMeta = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = readDocumentLocked(docId) ?: throw IOException("文档不存在或已被删除")
            val page = current.pages.firstOrNull { it.id == pageId } ?: throw IOException("页面不存在或已被删除")
            if (!DocumentGeometry.isValidQuad(corners)) {
                throw IOException("裁剪角点无效，请重新调整四角")
            }

            val processedName = processedFileNameFor(page.rawFile)
                ?: throw IOException("原始页面文件名不符合 page_{n}_raw.jpg 规则")
            val dir = documentDir(docId)
            val rawFile = resolveChild(dir, page.rawFile) ?: throw IOException("原始图片路径无效")
            if (!rawFile.isFile) throw IOException("原始图片文件缺失")
            val processedFile = resolveChild(dir, processedName) ?: throw IOException("成品图路径无效")

            // 角点与滤镜都未变化且成品图仍在时，直接沿用旧图与既有 OCR，
            // 避免无意义重编码改变文件版本，让有效 OCR 坐标被误判为过期。
            if (processedFile.isFile &&
                page.processedFile == processedFile.name &&
                page.filter == filter &&
                page.corners == corners
            ) {
                diagnostics.info("Processed", "裁剪与滤镜未变化，沿用现有成品图与 OCR：${processedFile.name}")
                return@withLock page
            }

            val backup = File(dir, "$processedName.bak")
            backup.delete()
            val hadOldProcessed = processedFile.isFile
            if (hadOldProcessed) {
                try {
                    moveAtomically(processedFile, backup)
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    throw IOException("无法备份旧成品图：${t.message ?: "未知错误"}", t)
                }
            }

            // 只有裁剪/滤镜/来源图片确实变化时才清除 OCR；未改动的页面保留既有 OCR。
            val ocrBecomesStale = page.ocrTextFile != null && (
                !hadOldProcessed ||
                    page.processedFile != processedFile.name ||
                    page.filter != filter ||
                    page.corners != corners
                )
            var persisted = false
            try {
                val result = PageProcessor.renderToJpeg(
                    rawFile = rawFile,
                    outputFile = processedFile,
                    corners = corners,
                    filter = filter,
                    jpegQuality = PageProcessor.PROCESSED_JPEG_QUALITY,
                )
                val updatedPage = page.copy(
                    processedFile = processedFile.name,
                    filter = filter,
                    corners = corners,
                    ocrTextFile = if (ocrBecomesStale) null else page.ocrTextFile,
                )
                val updatedDoc = current.copy(
                    pages = current.pages.map { if (it.id == pageId) updatedPage else it },
                    updatedAt = System.currentTimeMillis(),
                )
                persistMetadataLocked(updatedDoc)
                persisted = true
                mergeIntoKnown(updatedDoc)
                diagnostics.info(
                    "Processed",
                    "成品图已生成：${processedFile.name}，滤镜=${filter.displayName()}，" +
                        "${result.width}×${result.height} px，JPEG ${PageProcessor.PROCESSED_JPEG_QUALITY}，" +
                        "耗时 ${result.durationMs} ms，大小 ${formatBytesForLog(result.fileBytes)}",
                )
                if (ocrBecomesStale) {
                    val pageNumber = pageNumberFromRawFileName(page.rawFile)
                    if (pageNumber != null) {
                        deleteOcrFilesLocked(dir, pageNumber)
                    }
                    diagnostics.info(
                        "OCR",
                        "裁剪/滤镜已变化，旧 OCR 文本与坐标 JSON 已清除，需要重新识别：${page.rawFile}",
                    )
                }
                updatedPage
            } catch (t: Throwable) {
                // 元数据未提交时才回滚成品图，避免 metadata 与滤镜/角点不一致。
                if (!persisted) {
                    processedFile.delete()
                    if (backup.isFile) {
                        runCatching { moveAtomically(backup, processedFile) }
                            .onFailure { diagnostics.error("Processed", "恢复旧成品图失败：$processedName", it) }
                    }
                }
                if (t is CancellationException) throw t
                diagnostics.error("Processed", "生成页面成品图失败（docId=$docId, pageId=$pageId）", t)
                if (t is IOException) throw t
                throw IOException(t.message ?: "处理页面失败", t)
            } finally {
                if (persisted) backup.delete()
            }
        }
    }

    /**
     * 阶段三：导出双层 PDF（PDFBox-Android）。
     * processedFile 优先，无则回退 rawFile；有 OCR JSON 且 sourceFile 与当前图片一致的页面
     * 会附加不可见文字层，其余页面仍作为纯图片页正常导出。
     */
    suspend fun exportPdf(docId: String): PdfExportResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            val document = readDocumentLocked(docId) ?: throw IOException("文档不存在或已被删除")
            if (document.pages.isEmpty()) throw IOException("文档没有页面，无法导出 PDF")
            val dir = documentDir(docId)
            var fallbackToRaw = 0
            var ocrJsonProblems = 0
            val pages = document.pages.mapIndexed { index, page ->
                val processed = page.processedFile?.let { resolveChild(dir, it) }?.takeIf { it.isFile }
                val imageFile = if (processed != null) {
                    processed
                } else {
                    fallbackToRaw++
                    resolveChild(dir, page.rawFile)?.takeIf { it.isFile }
                        ?: throw IOException("第 ${index + 1} 页图片文件缺失，无法导出")
                }
                val ocr = if (page.ocrTextFile != null) {
                    readOcrJsonLocked(dir, page, imageFile).also { parsed ->
                        if (parsed == null) ocrJsonProblems++
                    }
                } else {
                    null
                }
                PdfPageInput(imageFile = imageFile, ocr = ocr)
            }
            val fontFile = modelStore.ensure(BundledModels.PdfFont)
            val output = File(dir, exportPdfFileName(docId))
            val tempDir = File(appContext.cacheDir, "pdfbox")
            val result = PdfExporter.export(
                pages = pages,
                outputFile = output,
                fontFile = fontFile,
                tempDir = tempDir,
            )
            diagnostics.info(
                "PDF",
                "PDF 导出完成（$PDF_EXPORTER_MODE）：${output.name}，${result.pageCount} 页，" +
                    "可搜索文字层 ${result.searchablePageCount} 页 / ${result.ocrLineCount} 行，" +
                    "纯图 ${result.pageCount - result.searchablePageCount} 页；" +
                    "耗时 ${result.durationMs} ms，大小 ${formatBytesForLog(result.fileBytes)}，" +
                    "嵌入 JPEG 质量 ${PdfExporter.EMBED_JPEG_QUALITY}（DCT 原样嵌入 ${formatBytesForLog(result.embeddedImageBytes)}），" +
                    "字体 ${result.fontFileName.ifEmpty { "未使用" }}（子集嵌入=${result.fontEmbeddedAsSubset}），" +
                    "回退原图 $fallbackToRaw 页，OCR JSON 缺失/失效 $ocrJsonProblems 页",
            )
            result
        }
    }

    /**
     * 保存某页 OCR 结果：文本写入 page_{n}_ocr.txt，结构化结果写入 page_{n}_ocr.json，
     * 并更新 metadata.json 的 ocrTextFile。写入前校验页面图片未在识别期间被重新裁剪。
     */
    suspend fun saveOcrResult(
        docId: String,
        pageId: String,
        expectedSourceFile: String,
        expectedSourceModifiedMs: Long,
        expectedSourceBytes: Long,
        result: OcrPageResult,
    ): PageMeta = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = readDocumentLocked(docId) ?: throw IOException("文档不存在或已被删除")
            val page = current.pages.firstOrNull { it.id == pageId }
                ?: throw IOException("页面不存在或已被删除")
            val dir = documentDir(docId)
            val currentSourceFile = currentImageFileLocked(dir, page)
                ?: throw IOException("页面图片文件缺失")
            val currentSource = currentSourceFile.name
            if (currentSource != expectedSourceFile ||
                currentSourceFile.lastModified() != expectedSourceModifiedMs ||
                currentSourceFile.length() != expectedSourceBytes
            ) {
                throw IOException("页面图像已被重新裁剪或替换，本次识别结果已丢弃，请重新识别")
            }
            val pageNumber = pageNumberFromRawFileName(page.rawFile)
                ?: throw IOException("原始页面文件名不符合 page_{n}_raw.jpg 规则")
            val textName = ocrFileName(pageNumber)
            val jsonName = ocrJsonFileName(pageNumber)
            val textFile = resolveChild(dir, textName) ?: throw IOException("OCR 文本路径无效")
            val jsonFile = resolveChild(dir, jsonName) ?: throw IOException("OCR JSON 路径无效")

            val normalized = result.copy(
                sourceFile = currentSource,
                sourceModifiedMs = currentSourceFile.lastModified(),
                sourceBytes = currentSourceFile.length(),
                fullText = result.lines.joinToString("\n") { it.text },
            )
            writeTextAtomic(textFile, normalized.fullText)
            writeTextAtomic(jsonFile, OcrCodec.encode(normalized))

            val updatedPage = page.copy(ocrTextFile = textName)
            val updatedDoc = current.copy(
                pages = current.pages.map { if (it.id == pageId) updatedPage else it },
            )
            persistMetadataLocked(updatedDoc)
            mergeIntoKnown(updatedDoc)
            diagnostics.info(
                "OCR",
                "OCR 结果已保存：${page.rawFile} → $textName / $jsonName，" +
                    "${normalized.lines.size} 行，文本 ${formatBytesForLog(textFile.length())}，" +
                    "JSON ${formatBytesForLog(jsonFile.length())}",
            )
            updatedPage
        }
    }

    suspend fun readOcrText(docId: String, pageId: String): String? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val doc = readDocumentLocked(docId) ?: return@withLock null
            val page = doc.pages.firstOrNull { it.id == pageId } ?: return@withLock null
            val name = page.ocrTextFile ?: return@withLock null
            val file = resolveChild(documentDir(docId), name)?.takeIf { it.isFile } ?: return@withLock null
            file.readText(Charsets.UTF_8)
        }
    }

    /** 按文档页面顺序返回各页已有 OCR 文本，供“查看识别文字 / 复制全部文本”使用。 */
    suspend fun readAllOcrTexts(docId: String): List<PageOcrText> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val doc = readDocumentLocked(docId) ?: return@withLock emptyList()
            val dir = documentDir(docId)
            doc.pages.mapIndexed { index, page ->
                val file = page.ocrTextFile?.let { resolveChild(dir, it) }?.takeIf { it.isFile }
                PageOcrText(
                    pageId = page.id,
                    displayIndex = index + 1,
                    text = file?.readText(Charsets.UTF_8),
                )
            }
        }
    }

    /** 安全解析文档目录下的直接子文件，阻止 metadata 中异常路径越界。 */
    fun resolveDocumentFile(docId: String, fileName: String): File? =
        resolveChild(documentDir(docId), fileName)

    fun documentDirectory(docId: String): File = documentDir(docId)

    private suspend fun importImages(
        inputs: List<PendingInput>,
        targetDocId: String?,
        source: PageSource,
        requestedName: String?,
    ): ImportOutcome = withContext(Dispatchers.IO) {
        mutex.withLock {
            val existing = targetDocId?.let { id ->
                readDocumentLocked(id) ?: throw IOException("文档不存在或已被删除")
            }
            val creating = existing == null
            val now = System.currentTimeMillis()
            val docId = existing?.docId ?: UUID.randomUUID().toString()
            val dir = documentDir(docId)
            if (!dir.exists() && !dir.mkdirs()) {
                throw IOException("无法创建文档目录")
            }

            val failures = mutableListOf<String>()
            val addedPages = mutableListOf<PageMeta>()
            val addedFiles = mutableListOf<File>()
            var nextPage = nextPageNumberFor(existing)
            var persisted = false

            try {
                inputs.forEachIndexed { index, input ->
                    var tempFile: File? = null
                    try {
                        tempFile = materialize(input)
                        val pageNumber = nextPage
                        val target = File(dir, rawFileName(pageNumber))
                        val normalized = ImageNormalizer.normalizeToJpeg(tempFile, target, RAW_JPEG_QUALITY)
                        addedFiles += target

                        val page = PageMeta(
                            id = UUID.randomUUID().toString(),
                            rawFile = target.name,
                            width = normalized.width,
                            height = normalized.height,
                            source = source,
                            addedAt = System.currentTimeMillis(),
                        )
                        addedPages += page
                        nextPage = pageNumber + 1

                        diagnostics.info(
                            "Image",
                            "全分辨率原图已保存：${target.name}，${normalized.width}×${normalized.height} px，" +
                                "来源=${source.displayName()}，EXIF 方向=${normalized.sourceOrientation}，" +
                                if (normalized.reencoded) {
                                    "已转为正向 JPEG（质量 $RAW_JPEG_QUALITY）"
                                } else {
                                    "无需旋转，保留原始 JPEG 字节"
                                } +
                                "，耗时 ${normalized.durationMs} ms，大小 ${formatBytesForLog(target.length())}",
                        )
                    } catch (t: Throwable) {
                        if (t is CancellationException) throw t
                        val message = describeFailure(index, inputs.size, t)
                        failures += message
                        diagnostics.error("Image", "图片处理失败：$message", t)
                    } finally {
                        tempFile?.delete()
                    }
                }

                if (addedPages.isEmpty()) {
                    if (creating) {
                        runCatching { dir.deleteRecursively() }
                    }
                    return@withLock ImportOutcome(
                        document = existing,
                        addedPages = 0,
                        failedImages = failures.size,
                        failures = failures,
                    )
                }

                val finalNow = System.currentTimeMillis()
                val base = existing ?: DocumentMeta(
                    docId = docId,
                    name = requestedName?.takeIf { it.isNotBlank() } ?: defaultDocumentName(now),
                    createdAt = now,
                    updatedAt = finalNow,
                )
                val merged = base.copy(
                    pages = base.pages + addedPages,
                    updatedAt = finalNow,
                    nextPageNumber = nextPage,
                )

                try {
                    persistMetadataLocked(merged)
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    throw IOException("保存文档信息失败：${t.message ?: "未知错误"}", t)
                }
                persisted = true

                mergeIntoKnown(merged)
                diagnostics.info(
                    "Document",
                    "文档「${merged.name}」现有 ${merged.pages.size} 页，本次新增 ${addedPages.size} 页" +
                        if (failures.isNotEmpty()) "，${failures.size} 张失败" else "",
                )
                ImportOutcome(
                    document = merged,
                    addedPages = addedPages.size,
                    failedImages = failures.size,
                    failures = failures,
                )
            } catch (t: Throwable) {
                if (!persisted) {
                    if (creating) {
                        runCatching { dir.deleteRecursively() }
                    } else {
                        addedFiles.forEach { runCatching { it.delete() } }
                    }
                }
                if (t is CancellationException) throw t
                if (t is IOException) throw t
                throw IOException(t.message ?: "导入失败", t)
            }
        }
    }

    private fun materialize(input: PendingInput): File = when (input) {
        is PendingInput.LocalFile -> {
            if (!input.file.isFile) throw IOException("相机输出文件不存在")
            input.file
        }

        is PendingInput.ContentUri -> {
            if (!importCacheDir.exists() && !importCacheDir.mkdirs()) {
                throw IOException("无法创建临时导入目录")
            }
            val temp = File.createTempFile("import_", ".img", importCacheDir)
            try {
                val inputStream = appContext.contentResolver.openInputStream(input.uri)
                    ?: throw IOException("无法读取所选图片")
                inputStream.use { source ->
                    FileOutputStream(temp).use { out ->
                        source.copyTo(out)
                        out.flush()
                        out.fd.sync()
                    }
                }
                if (temp.length() == 0L) throw IOException("所选图片为空文件")
                temp
            } catch (t: Throwable) {
                temp.delete()
                if (t is IOException) throw t
                throw IOException("读取图片失败：${t.message ?: "无可用权限或文件已损坏"}", t)
            }
        }
    }

    private fun nextPageNumberFor(meta: DocumentMeta?): Int {
        if (meta == null) return 1
        val maxFromPages = meta.pages.maxOfOrNull { page ->
            pageNumberFromRawFileName(page.rawFile) ?: 0
        } ?: 0
        return maxOf(meta.nextPageNumber, maxFromPages + 1, meta.pages.size + 1)
    }

    private fun readAllDocumentsLocked(): List<DocumentMeta> {
        if (!scansRoot.isDirectory) return emptyList()
        val dirs = scansRoot.listFiles()?.filter { it.isDirectory } ?: return emptyList()
        val result = mutableListOf<DocumentMeta>()
        for (dir in dirs) {
            val metaFile = File(dir, METADATA_FILE)
            if (!metaFile.isFile) continue
            val meta = runCatching {
                json.decodeFromString<DocumentMeta>(metaFile.readText())
            }.onFailure { error ->
                diagnostics.error("Repository", "读取文档元数据失败：${dir.name}/$METADATA_FILE", error)
            }.getOrNull() ?: continue
            if (meta.docId != dir.name) {
                diagnostics.warn("Repository", "忽略 docId 与目录名不一致的元数据：${dir.name}")
                continue
            }
            result += meta
        }
        return sortDocuments(result)
    }

    private fun readDocumentLocked(docId: String): DocumentMeta? {
        val metaFile = File(documentDir(docId), METADATA_FILE)
        if (!metaFile.isFile) return null
        return runCatching {
            json.decodeFromString<DocumentMeta>(metaFile.readText())
        }.onFailure { error ->
            diagnostics.error("Repository", "读取文档元数据失败：$docId/$METADATA_FILE", error)
        }.getOrNull()?.takeIf { it.docId == docId }
    }

    private fun persistMetadataLocked(meta: DocumentMeta) {
        val dir = documentDir(meta.docId)
        if (!dir.exists() && !dir.mkdirs()) {
            throw IOException("无法创建文档目录")
        }
        val temp = File(dir, "$METADATA_FILE.tmp")
        val target = File(dir, METADATA_FILE)
        try {
            val bytes = json.encodeToString(meta).toByteArray(Charsets.UTF_8)
            FileOutputStream(temp).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            moveAtomically(temp, target)
        } catch (t: Throwable) {
            temp.delete()
            if (t is IOException) throw t
            throw IOException(t.message ?: "写入元数据失败", t)
        }
    }

    private fun mergeIntoKnown(meta: DocumentMeta) {
        _documents.value = sortDocuments(_documents.value.filterNot { it.docId == meta.docId } + meta)
    }

    private fun sortDocuments(docs: List<DocumentMeta>): List<DocumentMeta> =
        docs.sortedWith(
            compareByDescending<DocumentMeta> { it.updatedAt }
                .thenByDescending { it.createdAt }
                .thenBy { it.docId },
        )

    private fun cleanupTrashLocked() {
        if (!trashRoot.isDirectory) return
        trashRoot.listFiles()?.forEach { item ->
            if (!item.deleteRecursively()) {
                diagnostics.warn("Repository", "清理回收目录失败：${item.name}")
            }
        }
    }

    private fun documentDir(docId: String): File = File(scansRoot, docId)

    private fun resolveChild(dir: File, fileName: String): File? {
        if (fileName.isBlank() || fileName.contains('/') || fileName.contains('\\')) return null
        return try {
            val canonicalDir = dir.canonicalFile
            val candidate = File(canonicalDir, fileName).canonicalFile
            if (candidate.parentFile == canonicalDir) candidate else null
        } catch (_: IOException) {
            null
        }
    }

    /** 当前展示/OCR/PDF 使用的页面图：有成品图优先，否则原图。 */
    private fun currentImageFileLocked(dir: File, page: PageMeta): File? {
        val processed = page.processedFile?.let { resolveChild(dir, it) }?.takeIf { it.isFile }
        if (processed != null) return processed
        return resolveChild(dir, page.rawFile)?.takeIf { it.isFile }
    }

    private fun readOcrJsonLocked(dir: File, page: PageMeta, imageFile: File): OcrPageResult? {
        val pageNumber = pageNumberFromRawFileName(page.rawFile) ?: return null
        val jsonFile = resolveChild(dir, ocrJsonFileName(pageNumber))?.takeIf { it.isFile } ?: run {
            diagnostics.warn("PDF", "OCR JSON 缺失，页面将以纯图片导出：${page.rawFile}")
            return null
        }
        return try {
            val parsed = OcrCodec.decode(jsonFile.readText(Charsets.UTF_8))
            val sourceNameChanged = parsed.sourceFile != imageFile.name
            val sourceVersionChanged = (parsed.sourceModifiedMs != 0L &&
                parsed.sourceModifiedMs != imageFile.lastModified()) ||
                (parsed.sourceBytes != 0L && parsed.sourceBytes != imageFile.length())
            if (sourceNameChanged || sourceVersionChanged) {
                diagnostics.warn(
                    "PDF",
                    "OCR JSON 与当前页面图不一致（记录=${parsed.sourceFile}，" +
                        "当前=${imageFile.name}），跳过该页文字层；请重新识别：${page.rawFile}",
                )
                null
            } else {
                parsed
            }
        } catch (t: Throwable) {
            diagnostics.error("PDF", "OCR JSON 解析失败，该页按纯图片导出：${jsonFile.name}", t)
            null
        }
    }

    private fun deleteOcrFilesLocked(dir: File, pageNumber: Int) {
        listOf(ocrFileName(pageNumber), ocrJsonFileName(pageNumber)).forEach { name ->
            val file = resolveChild(dir, name) ?: return@forEach
            if (file.isFile && !file.delete()) {
                diagnostics.warn("OCR", "旧 OCR 文件删除失败：${file.name}")
            }
        }
    }

    private fun writeTextAtomic(target: File, text: String) {
        val parent = target.parentFile ?: throw IOException("OCR 输出目录无效")
        if (!parent.exists() && !parent.mkdirs()) throw IOException("无法创建 OCR 输出目录")
        val temp = File(parent, target.name + ".part")
        temp.delete()
        try {
            FileOutputStream(temp).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            moveAtomically(temp, target)
        } catch (t: Throwable) {
            temp.delete()
            if (t is IOException) throw t
            throw IOException("写入 ${target.name} 失败：${t.message ?: "未知错误"}", t)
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

    private fun describeFailure(index: Int, total: Int, throwable: Throwable): String {
        val reason = throwable.message?.takeIf { it.isNotBlank() }
            ?: throwable.javaClass.simpleName
        return "第 ${index + 1}/${total} 张：$reason"
    }

    private fun formatBytesForLog(bytes: Long): String =
        if (bytes >= 1024L * 1024L) {
            "${bytes / (1024L * 1024L)} MB"
        } else {
            "${bytes / 1024L} KB"
        }
}
