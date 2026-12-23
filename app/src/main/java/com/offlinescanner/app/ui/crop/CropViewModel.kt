package com.offlinescanner.app.ui.crop

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.offlinescanner.app.OfflineScannerApp
import com.offlinescanner.app.cv.DocumentGeometry
import com.offlinescanner.app.cv.PageProcessor
import com.offlinescanner.app.data.FilterType
import com.offlinescanner.app.data.NormalizedPoint
import com.offlinescanner.app.data.PageMeta
import com.offlinescanner.app.data.defaultPageCorners
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

class CropViewModel(
    private val app: OfflineScannerApp,
    val docId: String,
    val pageId: String,
) : ViewModel() {

    data class UiState(
        val loading: Boolean = true,
        val loadError: String? = null,
        val page: PageMeta? = null,
        val rawFile: File? = null,
        val rawWidth: Int = 0,
        val rawHeight: Int = 0,
        val corners: List<NormalizedPoint> = defaultPageCorners(),
        val filter: FilterType = FilterType.ORIGINAL,
        val autoDetected: Boolean? = null,
        val previewBitmap: Bitmap? = null,
        val previewWidth: Int = 0,
        val previewHeight: Int = 0,
        val previewBusy: Boolean = false,
        val previewError: String? = null,
        val saving: Boolean = false,
    )

    sealed interface Event {
        data class Message(val text: String) : Event
        data object Saved : Event
    }

    private val repository = app.repository
    private val diagnostics = app.diagnostics

    private val _uiState = MutableStateFlow(UiState())
    val uiState = _uiState.asStateFlow()

    private val eventChannel = Channel<Event>(Channel.BUFFERED)
    val events = eventChannel.receiveAsFlow()

    private val previewMutex = Mutex()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var previewJob: Job? = null
    private var previewRequestId = 0L

    init {
        load()
    }

    override fun onCleared() {
        // ViewModel 可能比 Compose 组合存活更久（如配置变更），不能由 UI onDispose 直接 recycle。
        // 统一由 ViewModel 在替换/清理时延迟回收，确保旧 Bitmap 不再被任何帧绘制。
        _uiState.value.previewBitmap?.let(::schedulePreviewRecycle)
        super.onCleared()
    }

    private fun schedulePreviewRecycle(bitmap: Bitmap) {
        mainHandler.postDelayed({
            if (!bitmap.isRecycled) bitmap.recycle()
        }, PREVIEW_RECYCLE_DELAY_MS)
    }

    private fun load() {
        viewModelScope.launch {
            try {
                repository.refreshDocuments()
                val document = repository.documents.value.firstOrNull { it.docId == docId }
                    ?: throw IllegalStateException("文档不存在或已被删除")
                val page = document.pages.firstOrNull { it.id == pageId }
                    ?: throw IllegalStateException("页面不存在或已被删除")
                val rawFile = repository.resolveDocumentFile(docId, page.rawFile)
                    ?: throw IllegalStateException("原始图片路径无效")
                if (!rawFile.isFile) throw IllegalStateException("原始图片文件不存在")

                val dimensions = resolveDimensions(page, rawFile)
                var corners = page.corners
                var autoDetected: Boolean? = null

                // 没有成品图的新页面先在采样图上自动找边；已处理页面沿用已保存角点。
                if (page.processedFile == null) {
                    val detection = try {
                        withContext(Dispatchers.Default) {
                            PageProcessor.detectRawCorners(rawFile, segmenter = app.aiEdgeSegmenter)
                        }
                    } catch (t: Throwable) {
                        if (t is CancellationException) throw t
                        diagnostics.error("Crop", "自动找边失败：${page.rawFile}", t)
                        null
                    }
                    val detectedCorners = detection?.corners
                    if (detection != null && detectedCorners != null) {
                        corners = detectedCorners
                        autoDetected = true
                        diagnostics.info(
                            "Crop",
                            "高清自动找边成功：${page.rawFile}，分析帧 ${detection.frameWidth}×${detection.frameHeight}，" +
                                "策略=${detection.strategy}，最大轮廓 ${(detection.largestContourRatio * 100f).roundToInt()}%，" +
                                "耗时 ${detection.durationMs} ms，尝试 ${detection.attempts} 条路径",
                        )
                    } else {
                        corners = defaultPageCorners()
                        autoDetected = false
                        diagnostics.warn(
                            "Crop",
                            "高清自动找边未找到可靠四边形，使用整页四角：${page.rawFile}；" +
                                "原因=${detection?.failure?.label ?: "检测无结果"}，" +
                                "最大轮廓=${detection?.let { (it.largestContourRatio * 100f).roundToInt() } ?: 0}%，" +
                                "耗时=${detection?.durationMs ?: -1} ms；" +
                                "明细=${detection?.failureDetail ?: "-"}",
                        )
                    }
                }

                _uiState.value = UiState(
                    loading = false,
                    page = page,
                    rawFile = rawFile,
                    rawWidth = dimensions.first,
                    rawHeight = dimensions.second,
                    corners = corners,
                    filter = page.filter,
                    autoDetected = autoDetected,
                )
                requestPreview(debounceMs = 0L)
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                diagnostics.error("Crop", "加载裁剪页面失败：doc=$docId page=$pageId", t)
                _uiState.update {
                    it.copy(
                        loading = false,
                        loadError = t.message ?: "无法加载页面",
                    )
                }
                eventChannel.send(Event.Message("加载页面失败：${t.message ?: "请返回重试"}"))
            }
        }
    }

    private suspend fun resolveDimensions(page: PageMeta, rawFile: File): Pair<Int, Int> {
        if (page.width > 0 && page.height > 0) return page.width to page.height
        return withContext(Dispatchers.IO) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(rawFile.absolutePath, bounds)
            bounds.outWidth.coerceAtLeast(1) to bounds.outHeight.coerceAtLeast(1)
        }
    }

    fun onCornersChanged(corners: List<NormalizedPoint>) {
        if (corners.size != 4 || _uiState.value.saving) return
        val normalized = corners.map(DocumentGeometry::clampNormalized)
        if (normalized == _uiState.value.corners) return
        _uiState.update { it.copy(corners = normalized) }
        requestPreview(debounceMs = 160L)
    }

    fun onFilterSelected(filter: FilterType) {
        if (_uiState.value.saving || _uiState.value.filter == filter) return
        _uiState.update { it.copy(filter = filter) }
        requestPreview(debounceMs = 0L)
    }

    fun save() {
        val state = _uiState.value
        if (state.saving || state.loading) return
        if (!DocumentGeometry.isValidQuad(state.corners)) {
            eventChannel.trySend(Event.Message("四角连线交叉或裁剪区域过小，请调整角点"))
            return
        }
        _uiState.update { it.copy(saving = true) }
        viewModelScope.launch {
            try {
                repository.processPage(docId, pageId, state.corners, state.filter)
                eventChannel.send(Event.Saved)
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                diagnostics.error("Crop", "保存成品图失败：page=$pageId", t)
                eventChannel.send(Event.Message("保存失败：${t.message ?: "请重试"}"))
            } finally {
                _uiState.update { it.copy(saving = false) }
            }
        }
    }

    private fun requestPreview(debounceMs: Long) {
        previewJob?.cancel()
        val state = _uiState.value
        val rawFile = state.rawFile
        val corners = state.corners
        val filter = state.filter

        if (rawFile == null || !DocumentGeometry.isValidQuad(corners)) {
            previewRequestId++
            val oldPreview = _uiState.value.previewBitmap
            _uiState.update {
                it.copy(
                    previewBitmap = null,
                    previewWidth = 0,
                    previewHeight = 0,
                    previewBusy = false,
                    previewError = if (rawFile == null) null else "四角连线交叉或裁剪区域过小，请调整角点",
                )
            }
            oldPreview?.let(::schedulePreviewRecycle)
            return
        }

        val requestId = ++previewRequestId
        previewJob = viewModelScope.launch {
            if (debounceMs > 0L) delay(debounceMs)
            _uiState.update { it.copy(previewBusy = true, previewError = null) }
            // 预览计算在 JNI 内不可中断；用 NonCancellable 保证结果要么展示，要么被显式 recycle。
            val result = withContext(NonCancellable) {
                previewMutex.withLock {
                    if (requestId != previewRequestId) {
                        null
                    } else {
                        withContext(Dispatchers.Default) {
                            try {
                                PageProcessor.renderPreview(
                                    rawFile = rawFile,
                                    corners = corners,
                                    filter = filter,
                                    maxDimension = PageProcessor.PREVIEW_LONG_EDGE,
                                )
                            } catch (t: Throwable) {
                                diagnostics.error("Crop", "生成滤镜预览失败：page=$pageId", t)
                                null
                            }
                        }
                    }
                }
            }

            if (requestId != previewRequestId || !isActive) {
                result?.bitmap?.recycle()
                return@launch
            }
            val oldPreview = _uiState.value.previewBitmap
            if (result == null) {
                _uiState.update {
                    it.copy(
                        previewBitmap = null,
                        previewWidth = 0,
                        previewHeight = 0,
                        previewBusy = false,
                        previewError = "当前角点无法生成预览，请调整四角",
                    )
                }
                oldPreview?.let(::schedulePreviewRecycle)
            } else {
                _uiState.update {
                    it.copy(
                        previewBitmap = result.bitmap,
                        previewWidth = result.width,
                        previewHeight = result.height,
                        previewBusy = false,
                        previewError = null,
                    )
                }
                if (oldPreview != null && oldPreview !== result.bitmap) {
                    schedulePreviewRecycle(oldPreview)
                }
            }
        }
    }

    companion object {
        private const val PREVIEW_RECYCLE_DELAY_MS = 250L

        fun factory(
            application: Application,
            docId: String,
            pageId: String,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                CropViewModel(application.applicationContext as OfflineScannerApp, docId, pageId)
            }
        }
    }
}
