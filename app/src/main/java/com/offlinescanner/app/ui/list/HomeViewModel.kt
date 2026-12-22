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

    private val messageChannel = Channel<String>(Channel.BUFFERED)
    val messages = messageChannel.receiveAsFlow()

    init {
        viewModelScope.launch {
            try {
                repository.refreshDocuments()
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                diagnostics.error("Home", "读取本地文档列表失败", t)
                messageChannel.send("读取本地文档失败，请查看诊断日志")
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
                messageChannel.send(outcome.summaryMessage())
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                diagnostics.error("Home", "相册导入失败", t)
                messageChannel.send("导入失败：${t.message ?: "请查看诊断日志"}")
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
