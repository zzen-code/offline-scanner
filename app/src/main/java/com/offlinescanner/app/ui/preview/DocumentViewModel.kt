package com.offlinescanner.app.ui.preview

import android.app.Application
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.offlinescanner.app.OfflineScannerApp
import com.offlinescanner.app.data.DocumentMeta
import com.offlinescanner.app.data.PageMeta
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

class DocumentViewModel(
    private val app: OfflineScannerApp,
    val docId: String,
) : ViewModel() {

    data class UiState(
        val loading: Boolean = true,
        val document: DocumentMeta? = null,
        val busy: Boolean = false,
        val ocrRunning: Boolean = false,
        val ocrCompleted: Int = 0,
        val ocrTotal: Int = 0,
        val ocrCurrentDisplayPage: Int = 0,
        val ocrRecognizedLines: Int = 0,
    )

    sealed interface Event {
        data class Message(val text: String) : Event
        data class SharePdf(val file: File) : Event
        data class OpenCrop(val pageId: String) : Event
        data object Deleted : Event
    }

    private val repository = app.repository
    private val diagnostics = app.diagnostics

    private val _uiState = MutableStateFlow(UiState())
    val uiState = _uiState.asStateFlow()

    private val eventChannel = Channel<Event>(Channel.BUFFERED)
    val events = eventChannel.receiveAsFlow()

    init {
        viewModelScope.launch {
            try {
                repository.refreshDocuments()
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                diagnostics.error("Document", "读取文档失败：$docId", t)
                eventChannel.send(Event.Message("读取文档失败，请查看诊断日志"))
            } finally {
                _uiState.update { it.copy(loading = false) }
            }
            repository.documents.collect { docs ->
                _uiState.update {
                    it.copy(
                        document = docs.firstOrNull { doc -> doc.docId == docId },
                        loading = false,
                    )
                }
            }
        }
    }

    fun deletePage(pageId: String) {
        runBusy(tag = "Document", fallbackMessage = "删除页面失败") {
            val deleted = repository.deletePage(docId, pageId)
            eventChannel.send(
                Event.Message(if (deleted) "已删除该页原图" else "该页面已不存在"),
            )
        }
    }

    fun deleteDocument() {
        runBusy(tag = "Document", fallbackMessage = "删除文档失败") {
            val deleted = repository.deleteDocument(docId)
            if (deleted) {
                eventChannel.send(Event.Deleted)
            } else {
                eventChannel.send(Event.Message("文档已不存在"))
            }
        }
    }

    fun importFromGallery(uris: List<Uri>) {
        if (uris.isEmpty()) return
        runBusy(tag = "Document", fallbackMessage = "相册导入失败") {
            val outcome = repository.importFromGallery(uris, targetDocId = docId)
            val document = outcome.document
            val firstAddedPage = document?.pages?.takeLast(outcome.addedPages)?.firstOrNull()
            if (outcome.addedPages > 0 && document != null && firstAddedPage != null) {
                eventChannel.send(Event.OpenCrop(firstAddedPage.id))
            } else {
                eventChannel.send(Event.Message(outcome.summaryMessage()))
            }
        }
    }

    fun rawFileFor(page: PageMeta): File? =
        repository.resolveDocumentFile(docId, page.rawFile)

    /** 有成品图时优先展示/使用成品图，否则回退全分辨率原图。 */
    fun displayFileFor(page: PageMeta): File? {
        val processed = page.processedFile?.let { repository.resolveDocumentFile(docId, it) }
        if (processed != null && processed.isFile) return processed
        return rawFileFor(page)
    }

    /**
     * 批量 OCR：优先只处理尚未识别的页面；若所有页都已识别，则重新识别全部。
     * OCR 使用独立运行状态，不占用 busy，因此返回、查看页面都不会被阻塞。
     */
    fun recognizeMissingOrAllPages() {
        val doc = _uiState.value.document ?: return
        if (doc.pages.isEmpty() || _uiState.value.ocrRunning || _uiState.value.busy) return
        val missing = doc.pages.filter { it.ocrTextFile == null }
        startOcr(if (missing.isNotEmpty()) missing else doc.pages)
    }

    fun recognizePage(pageId: String) {
        if (_uiState.value.ocrRunning || _uiState.value.busy) return
        val page = _uiState.value.document?.pages?.firstOrNull { it.id == pageId } ?: return
        startOcr(listOf(page))
    }

    private fun startOcr(targets: List<PageMeta>) {
        if (targets.isEmpty() || _uiState.value.ocrRunning) return
        _uiState.update {
            it.copy(
                ocrRunning = true,
                ocrCompleted = 0,
                ocrTotal = targets.size,
                ocrCurrentDisplayPage = 0,
                ocrRecognizedLines = 0,
            )
        }
        viewModelScope.launch {
            var succeeded = 0
            var lines = 0
            var failures = 0
            var lastFailure: String? = null
            try {
                for ((index, target) in targets.withIndex()) {
                    ensureActive()
                    val doc = repository.documents.value.firstOrNull { it.docId == docId }
                    val page = doc?.pages?.firstOrNull { it.id == target.id }
                    val displayPage = doc?.pages?.indexOfFirst { it.id == target.id }?.plus(1) ?: 0
                    _uiState.update {
                        it.copy(
                            ocrCompleted = index,
                            ocrCurrentDisplayPage = displayPage,
                            ocrTotal = targets.size,
                        )
                    }
                    if (page == null) {
                        failures++
                        lastFailure = "页面已被删除"
                        continue
                    }
                    try {
                        val sourceFile = displayFileFor(page)
                            ?: throw IllegalStateException("页面图片缺失")
                        val sourceModifiedMs = sourceFile.lastModified()
                        val sourceBytes = sourceFile.length()
                        val result = withContext(Dispatchers.Default) {
                            app.ocrEngine.recognizeFile(sourceFile)
                        }
                        repository.saveOcrResult(
                            docId = docId,
                            pageId = page.id,
                            expectedSourceFile = sourceFile.name,
                            expectedSourceModifiedMs = sourceModifiedMs,
                            expectedSourceBytes = sourceBytes,
                            result = result,
                        )
                        succeeded++
                        lines += result.lines.size
                        _uiState.update {
                            it.copy(
                                ocrCompleted = index + 1,
                                ocrRecognizedLines = lines,
                            )
                        }
                    } catch (c: CancellationException) {
                        throw c
                    } catch (t: Throwable) {
                        failures++
                        lastFailure = t.message ?: t.javaClass.simpleName
                        diagnostics.error(
                            "OCR",
                            "OCR 失败：doc=$docId page=${page.id} source=${displayFileFor(page)?.name ?: "-"}",
                            t,
                        )
                        _uiState.update {
                            it.copy(
                                ocrCompleted = index + 1,
                                ocrRecognizedLines = lines,
                            )
                        }
                    }
                }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                diagnostics.error("OCR", "OCR 批处理异常：doc=$docId", t)
                lastFailure = t.message ?: t.javaClass.simpleName
            } finally {
                _uiState.update {
                    it.copy(
                        ocrRunning = false,
                        ocrCurrentDisplayPage = 0,
                    )
                }
            }
            val message = when {
                failures == 0 && succeeded > 0 -> "OCR 完成：$succeeded 页，共 $lines 行"
                succeeded > 0 -> "OCR 部分完成：$succeeded/$targets.size 页，$lines 行；$failures 页失败：${lastFailure ?: "请查看诊断日志"}"
                else -> "OCR 失败：${lastFailure ?: "请查看诊断日志"}"
            }
            eventChannel.trySend(Event.Message(message))
        }
    }

    /** 供“复制全部文字”使用；跨页以空行分隔，不添加页标题，保持纯文本可直接粘贴。 */
    suspend fun allOcrText(): String =
        repository.readAllOcrTexts(docId)
            .mapNotNull { it.text?.takeIf(String::isNotEmpty) }
            .joinToString("\n\n")

    suspend fun ocrTextFor(pageId: String): String? = repository.readOcrText(docId, pageId)

    /** share=true：先导出再唤起系统分享面板；false：仅导出并提示结果。 */
    fun exportPdf(share: Boolean) {
        runBusy(tag = "PDF", fallbackMessage = if (share) "导出并分享 PDF 失败" else "导出 PDF 失败") {
            val result = repository.exportPdf(docId)
            if (share) {
                eventChannel.send(Event.SharePdf(result.file))
            } else {
                eventChannel.send(
                    Event.Message(
                        "PDF 已导出：${result.file.name}（${result.pageCount} 页，${formatPdfSize(result.fileBytes)}）",
                    ),
                )
            }
        }
    }

    private fun formatPdfSize(bytes: Long): String =
        if (bytes >= 1024L * 1024L) {
            String.format(Locale.CHINA, "%.1f MB", bytes / (1024.0 * 1024.0))
        } else {
            "${bytes / 1024L} KB"
        }

    private fun runBusy(
        tag: String,
        fallbackMessage: String,
        block: suspend () -> Unit,
    ) {
        if (_uiState.value.busy) return
        _uiState.update { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                block()
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                diagnostics.error(tag, fallbackMessage, t)
                eventChannel.send(Event.Message("$fallbackMessage：${t.message ?: "请查看诊断日志"}"))
            } finally {
                _uiState.update { it.copy(busy = false) }
            }
        }
    }

    companion object {
        fun factory(application: Application, docId: String): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                DocumentViewModel(application.applicationContext as OfflineScannerApp, docId)
            }
        }
    }
}
