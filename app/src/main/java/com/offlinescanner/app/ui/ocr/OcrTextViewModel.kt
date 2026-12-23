package com.offlinescanner.app.ui.ocr

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.offlinescanner.app.OfflineScannerApp
import com.offlinescanner.app.data.PageOcrText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class OcrTextViewModel(
    private val app: OfflineScannerApp,
    private val docId: String,
) : ViewModel() {

    data class UiState(
        val loading: Boolean = true,
        val documentName: String = "",
        val pages: List<PageOcrText> = emptyList(),
        val error: String? = null,
    )

    private val repository = app.repository
    private val diagnostics = app.diagnostics

    private val _uiState = MutableStateFlow(UiState())
    val uiState = _uiState.asStateFlow()

    init {
        reload()
    }

    fun reload() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(loading = true, error = null)
            try {
                repository.refreshDocuments()
                val document = repository.documents.value.firstOrNull { it.docId == docId }
                    ?: throw IllegalStateException("文档不存在或已被删除")
                val pages = repository.readAllOcrTexts(docId)
                _uiState.value = UiState(
                    loading = false,
                    documentName = document.name,
                    pages = pages,
                )
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                diagnostics.error("OCR", "读取 OCR 文本页失败：doc=$docId", t)
                _uiState.value = UiState(
                    loading = false,
                    error = t.message ?: "读取识别文字失败",
                )
            }
        }
    }

    companion object {
        fun factory(application: Application, docId: String): ViewModelProvider.Factory =
            viewModelFactory {
                initializer {
                    OcrTextViewModel(application.applicationContext as OfflineScannerApp, docId)
                }
            }
    }
}
