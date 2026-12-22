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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

class DocumentViewModel(
    private val app: OfflineScannerApp,
    val docId: String,
) : ViewModel() {

    data class UiState(
        val loading: Boolean = true,
        val document: DocumentMeta? = null,
        val busy: Boolean = false,
    )

    sealed interface Event {
        data class Message(val text: String) : Event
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
            eventChannel.send(Event.Message(outcome.summaryMessage()))
        }
    }

    fun rawFileFor(page: PageMeta): File? =
        repository.resolveDocumentFile(docId, page.rawFile)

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
