package com.offlinescanner.app.ui.camera

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.offlinescanner.app.OfflineScannerApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import java.io.File

class CameraViewModel(
    private val app: OfflineScannerApp,
    private val targetDocId: String?,
) : ViewModel() {

    data class UiState(val saving: Boolean = false)

    sealed interface Event {
        data class Saved(val docId: String, val pageId: String) : Event
        data class Message(val text: String) : Event
    }

    private val repository = app.repository
    private val diagnostics = app.diagnostics

    private val _uiState = MutableStateFlow(UiState())
    val uiState = _uiState.asStateFlow()

    private val eventChannel = Channel<Event>(Channel.BUFFERED)
    val events = eventChannel.receiveAsFlow()

    /** CameraX 已将全分辨率 JPEG 写入 tempFile；这里在后台完成 Exif 矫正与入库。 */
    fun onImageCaptured(tempFile: File) {
        if (_uiState.value.saving) {
            tempFile.delete()
            return
        }
        // 同步置位，避免极短时间内的重复保存。
        _uiState.value = UiState(saving = true)
        viewModelScope.launch {
            try {
                val outcome = repository.addCameraImage(targetDocId, tempFile)
                val document = outcome.document
                val addedPage = document?.pages?.lastOrNull()
                if (outcome.addedPages > 0 && document != null && addedPage != null) {
                    eventChannel.send(Event.Saved(document.docId, addedPage.id))
                } else {
                    eventChannel.send(
                        Event.Message(outcome.failures.firstOrNull() ?: "照片处理失败，请重试"),
                    )
                }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                diagnostics.error("Camera", "保存全分辨率照片失败", t)
                eventChannel.send(Event.Message("保存失败：${t.message ?: "请重试或查看诊断日志"}"))
            } finally {
                tempFile.delete()
                _uiState.value = UiState(saving = false)
            }
        }
    }

    fun onCaptureError(message: String, throwable: Throwable? = null) {
        diagnostics.error("Camera", message, throwable)
        eventChannel.trySend(Event.Message(message))
    }

    companion object {
        fun factory(
            application: Application,
            targetDocId: String?,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                CameraViewModel(application.applicationContext as OfflineScannerApp, targetDocId)
            }
        }
    }
}
