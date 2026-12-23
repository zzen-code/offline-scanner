package com.offlinescanner.app.ui.list

import android.app.Application
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.offlinescanner.app.OfflineScannerApp
import com.offlinescanner.app.data.DocumentMeta
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import java.io.File

class HomeViewModel(private val app: OfflineScannerApp) : ViewModel() {

    private val repository = app.repository
    private val diagnostics = app.diagnostics

    val documents = repository.documents

    private val _isLoading = MutableStateFlow(true)
    val isLoading = _isLoading.asStateFlow()

    private val _isImporting = MutableStateFlow(false)
    val isImporting = _isImporting.asStateFlow()

    sealed interface Event {
        data class Message(val text: String) : Event
        data class OpenCrop(val docId: String, val pageId: String) : Event
    }

    private val eventChannel = Channel<Event>(Channel.BUFFERED)
    val events = eventChannel.receiveAsFlow()

    init {
        viewModelScope.launch {
            try {
                repository.refreshDocuments()
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                diagnostics.error("Home", "读取本地文档列表失败", t)
                eventChannel.send(Event.Message("读取本地文档失败，请查看诊断日志"))
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun importFromGallery(uris: List<Uri>) {
        if (uris.isEmpty() || _isImporting.value) return
        _isImporting.value = true
        viewModelScope.launch {
            try {
                val outcome = repository.importFromGallery(uris, targetDocId = null)
                val document = outcome.document
                val firstAddedPage = document?.pages?.takeLast(outcome.addedPages)?.firstOrNull()
                if (outcome.addedPages > 0 && document != null && firstAddedPage != null) {
                    eventChannel.send(Event.OpenCrop(document.docId, firstAddedPage.id))
                } else {
                    eventChannel.send(Event.Message(outcome.summaryMessage()))
                }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                diagnostics.error("Home", "相册导入失败", t)
                eventChannel.send(Event.Message("导入失败：${t.message ?: "请查看诊断日志"}"))
            } finally {
                _isImporting.value = false
            }
        }
    }

    fun thumbnailFile(doc: DocumentMeta): File? =
        doc.pages.firstOrNull()?.let { repository.resolveDocumentFile(doc.docId, it.rawFile) }

    companion object {
        fun factory(application: Application): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                HomeViewModel(application.applicationContext as OfflineScannerApp)
            }
        }
    }
}
