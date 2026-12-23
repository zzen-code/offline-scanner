package com.offlinescanner.app.ui.preview

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.offlinescanner.app.OfflineScannerApp
import com.offlinescanner.app.R
import com.offlinescanner.app.data.MAX_IMPORT_IMAGES
import com.offlinescanner.app.data.PageMeta
import com.offlinescanner.app.data.displayName
import com.offlinescanner.app.ui.components.FileImage
import com.offlinescanner.app.ui.components.copyPlainText
import com.offlinescanner.app.ui.components.formatBytes
import com.offlinescanner.app.ui.components.formatDocumentTime
import kotlinx.coroutines.launch
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentScreen(
    onBack: () -> Unit,
    onOpenPage: (String) -> Unit,
    onEditPage: (String) -> Unit,
    onAddFromCamera: () -> Unit,
    onOpenOcrText: () -> Unit,
    viewModel: DocumentViewModel,
) {
    val context = LocalContext.current
    val app = remember(context) { context.applicationContext as OfflineScannerApp }
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var pageToDelete by remember { mutableStateOf<PageMeta?>(null) }
    var confirmDeleteDocument by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val copyAllOcr: () -> Unit = {
        scope.launch {
            try {
                val text = viewModel.allOcrText()
                when {
                    text.isBlank() -> snackbarHostState.showSnackbar("还没有可复制的识别文字")
                    copyPlainText(context, "OCR 文字", text) ->
                        snackbarHostState.showSnackbar("已复制全部识别文字")

                    else -> snackbarHostState.showSnackbar("系统剪贴板不可用")
                }
            } catch (t: Throwable) {
                app.diagnostics.error("OCR", "复制全部识别文字失败", t)
                snackbarHostState.showSnackbar("读取识别文字失败：${t.message ?: "请查看诊断日志"}")
            }
        }
    }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(MAX_IMPORT_IMAGES),
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.importFromGallery(uris)
        }
    }
    val launchPicker = {
        if (!state.busy) {
            imagePicker.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
            )
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is DocumentViewModel.Event.OpenCrop -> onEditPage(event.pageId)
                is DocumentViewModel.Event.Message -> snackbarHostState.showSnackbar(event.text)
                is DocumentViewModel.Event.SharePdf -> {
                    runCatching { launchPdfShare(context, event.file) }.onFailure { error ->
                        app.diagnostics.error("PDF", "唤起系统分享失败", error)
                        snackbarHostState.showSnackbar("无法分享 PDF：${error.message ?: "请查看诊断日志"}")
                    }
                }

                DocumentViewModel.Event.Deleted -> onBack()
            }
        }
    }

    BackHandler(enabled = state.busy) { }

    val document = state.document

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = document?.name ?: "文档",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack, enabled = !state.busy) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回",
                        )
                    }
                },
                actions = {
                    if (document != null) {
                        IconButton(
                            onClick = { confirmDeleteDocument = true },
                            enabled = !state.busy,
                        ) {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = "删除文档",
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
        bottomBar = {
            if (document != null && !state.loading) {
                DocumentBottomBar(
                    enabled = !state.busy,
                    onCamera = onAddFromCamera,
                    onGallery = launchPicker,
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            when {
                state.loading -> {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                }

                document == null -> {
                    MissingDocument(onBack = onBack)
                }

                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        item {
                            Column(modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)) {
                                Text(
                                    text = "${document.pages.size} 页 · 创建于 ${formatDocumentTime(document.createdAt)}",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = "每页保留全分辨率正向原图；可裁剪、切换滤镜、离线识别文字并导出双层可搜索 PDF，全部在本机完成。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        if (document.pages.isNotEmpty()) {
                            item {
                                DocumentPdfActions(
                                    enabled = !state.busy && !state.ocrRunning,
                                    onExport = { viewModel.exportPdf(share = false) },
                                    onShare = { viewModel.exportPdf(share = true) },
                                )
                            }
                            item {
                                DocumentOcrActions(
                                    pageCount = document.pages.size,
                                    recognizedCount = document.pages.count { it.ocrTextFile != null },
                                    enabled = !state.busy,
                                    ocrRunning = state.ocrRunning,
                                    ocrCompleted = state.ocrCompleted,
                                    ocrTotal = state.ocrTotal,
                                    ocrCurrentPage = state.ocrCurrentDisplayPage,
                                    ocrRecognizedLines = state.ocrRecognizedLines,
                                    onRecognize = { viewModel.recognizeMissingOrAllPages() },
                                    onOpenText = onOpenOcrText,
                                    onCopyAll = copyAllOcr,
                                )
                            }
                        }

                        if (document.pages.isEmpty()) {
                            item { EmptyPages() }
                        } else {
                            itemsIndexed(
                                items = document.pages,
                                key = { _, page -> page.id },
                            ) { index, page ->
                                val displayFile = remember(page.processedFile, page.rawFile) {
                                    viewModel.displayFileFor(page)
                                }
                                PageCard(
                                    displayIndex = index,
                                    page = page,
                                    displayFile = displayFile,
                                    enabled = !state.busy,
                                    onView = { onOpenPage(page.id) },
                                    onEdit = { onEditPage(page.id) },
                                    onDelete = { pageToDelete = page },
                                )
                            }
                        }

                        item {
                            Text(
                                text = "所有文件仅保存在应用私有目录，不会上传网络。",
                                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }

            if (state.busy) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().align(Alignment.TopCenter),
                )
            }
        }
    }

    pageToDelete?.let { page ->
        val displayIndex = document?.pages?.indexOfFirst { it.id == page.id } ?: -1
        AlertDialog(
            onDismissRequest = { if (!state.busy) pageToDelete = null },
            title = { Text("删除这一页？") },
            text = { Text("将删除第 ${displayIndex + 1} 页的原图与已生成成品图，操作不可恢复。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        pageToDelete = null
                        viewModel.deletePage(page.id)
                    },
                    enabled = !state.busy,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) {
                    Text("删除")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pageToDelete = null },
                    enabled = !state.busy,
                ) {
                    Text("取消")
                }
            },
        )
    }

    if (confirmDeleteDocument && document != null) {
        AlertDialog(
            onDismissRequest = { if (!state.busy) confirmDeleteDocument = false },
            title = { Text("删除整个文档？") },
            text = {
                Text("将删除「${document.name}」的全部 ${document.pages.size} 页原图、成品图与导出的 PDF，操作不可恢复。")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDeleteDocument = false
                        viewModel.deleteDocument()
                    },
                    enabled = !state.busy,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) {
                    Text("删除文档")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmDeleteDocument = false },
                    enabled = !state.busy,
                ) {
                    Text("取消")
                }
            },
        )
    }
}

@Composable
private fun DocumentBottomBar(
    enabled: Boolean,
    onCamera: () -> Unit,
    onGallery: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 3.dp,
        shadowElevation = 10.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedButton(
                onClick = onGallery,
                enabled = enabled,
                modifier = Modifier.weight(1f).height(48.dp),
                shape = RoundedCornerShape(14.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_photo_library),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text("相册添加")
            }
            Button(
                onClick = onCamera,
                enabled = enabled,
                modifier = Modifier.weight(1f).height(48.dp),
                shape = RoundedCornerShape(14.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_camera_alt),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text("继续拍摄")
            }
        }
    }
}

@Composable
private fun DocumentOcrActions(
    pageCount: Int,
    recognizedCount: Int,
    enabled: Boolean,
    ocrRunning: Boolean,
    ocrCompleted: Int,
    ocrTotal: Int,
    ocrCurrentPage: Int,
    ocrRecognizedLines: Int,
    onRecognize: () -> Unit,
    onOpenText: () -> Unit,
    onCopyAll: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "识别文字（OCR）",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (recognizedCount > 0) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer
                    },
                ) {
                    Text(
                        text = "已识别 $recognizedCount / $pageCount 页",
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (recognizedCount > 0) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        },
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = "离线中文印刷体识别（PP-OCRv4）。只识别当前成品图；重新裁剪或更换滤镜后，旧文字会自动清除并提示重新识别。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (ocrRunning) {
                Spacer(Modifier.height(10.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "正在识别：已完成 $ocrCompleted/$ocrTotal 页" +
                        (if (ocrCurrentPage > 0) "，当前第 $ocrCurrentPage 页" else "") +
                        "，累计 $ocrRecognizedLines 行。可返回或继续浏览，识别不会阻塞界面。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                FilledTonalButton(
                    onClick = onRecognize,
                    enabled = enabled && !ocrRunning && pageCount > 0,
                    modifier = Modifier.weight(1f).height(44.dp),
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(horizontal = 6.dp),
                ) {
                    Text(
                        text = when {
                            ocrRunning -> "识别中…"
                            recognizedCount < pageCount -> "识别缺失页"
                            else -> "重新识别全部"
                        },
                    )
                }
                OutlinedButton(
                    onClick = onOpenText,
                    enabled = pageCount > 0,
                    modifier = Modifier.weight(1f).height(44.dp),
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(horizontal = 6.dp),
                ) {
                    Text("查看文字")
                }
            }
            TextButton(
                onClick = onCopyAll,
                enabled = recognizedCount > 0,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("一键复制全部文字")
            }
        }
    }
}

@Composable
private fun DocumentPdfActions(
    enabled: Boolean,
    onExport: () -> Unit,
    onShare: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        FilledTonalButton(
            onClick = onExport,
            enabled = enabled,
            modifier = Modifier.weight(1f).height(46.dp),
            shape = RoundedCornerShape(14.dp),
            contentPadding = PaddingValues(horizontal = 8.dp),
        ) {
            Text("导出 PDF")
        }
        OutlinedButton(
            onClick = onShare,
            enabled = enabled,
            modifier = Modifier.weight(1f).height(46.dp),
            shape = RoundedCornerShape(14.dp),
            contentPadding = PaddingValues(horizontal = 8.dp),
        ) {
            Icon(
                imageVector = Icons.Default.Share,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text("分享 PDF")
        }
    }
}

private fun launchPdfShare(context: Context, file: File) {
    if (!file.isFile) throw IllegalStateException("PDF 文件不存在")
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val sendIntent = Intent(Intent.ACTION_SEND).apply {
        type = "application/pdf"
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri("PDF", uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(sendIntent, "分享 PDF"))
}

@Composable
private fun PageCard(
    displayIndex: Int,
    page: PageMeta,
    displayFile: File?,
    enabled: Boolean,
    onView: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    val fileSize = remember(displayFile?.absolutePath, displayFile?.lastModified()) {
        if (displayFile != null && displayFile.isFile) displayFile.length() else 0L
    }
    val processed = page.processedFile != null
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = shape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FileImage(
                file = displayFile,
                contentDescription = "第 ${displayIndex + 1} 页${if (processed) "成品图" else "原图"}缩略图",
                modifier = Modifier
                    .width(104.dp)
                    .height(136.dp)
                    .clip(RoundedCornerShape(14.dp)),
                contentScale = ContentScale.Crop,
                maxDimension = 384,
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "第 ${displayIndex + 1} 页",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    IconButton(onClick = onDelete, enabled = enabled) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = "删除第 ${displayIndex + 1} 页",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Text(
                    text = "${page.source.displayName()} · 原图 ${page.width} × ${page.height} px",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = if (processed) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer
                        },
                    ) {
                        Text(
                            text = if (processed) page.filter.displayName() else "待处理",
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (processed) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            },
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = formatBytes(fileSize) + " · " +
                            if (page.ocrTextFile != null) "OCR 已识别" else "OCR 未识别",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = onView,
                        enabled = enabled,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text("查看")
                    }
                    TextButton(
                        onClick = onEdit,
                        enabled = enabled,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text(if (processed) "重新裁剪" else "裁剪 / 滤镜")
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyPages() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_document_scan),
                contentDescription = null,
                modifier = Modifier.size(56.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(14.dp))
            Text(
                text = "这个文档还没有页面",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "点击下方「继续拍摄」或「相册添加」加入页面。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun MissingDocument(onBack: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = "文档不存在或已被删除",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "它可能已经在列表中被移除。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(20.dp))
        Button(onClick = onBack) {
            Text("返回列表")
        }
    }
}
