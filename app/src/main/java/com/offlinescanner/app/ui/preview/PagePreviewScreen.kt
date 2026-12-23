package com.offlinescanner.app.ui.preview

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.offlinescanner.app.data.displayName
import com.offlinescanner.app.ui.components.FileImage
import com.offlinescanner.app.ui.components.ForceDarkSystemBars
import com.offlinescanner.app.ui.components.copyPlainText
import com.offlinescanner.app.ui.components.formatBytes
import kotlinx.coroutines.launch

@Composable
fun PagePreviewScreen(
    pageId: String,
    onBack: () -> Unit,
    viewModel: DocumentViewModel,
) {
    ForceDarkSystemBars()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val page = state.document?.pages?.firstOrNull { it.id == pageId }
    val displayFile = remember(page?.processedFile, page?.rawFile) {
        page?.let { viewModel.displayFileFor(it) }
    }
    val fileSize = remember(displayFile?.absolutePath, displayFile?.lastModified()) {
        if (displayFile != null && displayFile.isFile) displayFile.length() else 0L
    }
    val showingProcessed = page?.processedFile != null
    val recognized = page?.ocrTextFile != null

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is DocumentViewModel.Event.Message -> {
                    Toast.makeText(context, event.text, Toast.LENGTH_SHORT).show()
                }

                DocumentViewModel.Event.Deleted -> onBack()
                else -> Unit
            }
        }
    }

    val copyCurrent: () -> Unit = {
        scope.launch {
            try {
                val text = viewModel.ocrTextFor(pageId)
                when {
                    text.isNullOrBlank() -> Toast.makeText(
                        context,
                        "此页没有可复制的识别文字",
                        Toast.LENGTH_SHORT,
                    ).show()

                    copyPlainText(context, "本页 OCR 文字", text) -> Toast.makeText(
                        context,
                        "已复制本页识别文字",
                        Toast.LENGTH_SHORT,
                    ).show()

                    else -> Toast.makeText(context, "系统剪贴板不可用", Toast.LENGTH_SHORT).show()
                }
            } catch (t: Throwable) {
                Toast.makeText(
                    context,
                    "读取识别文字失败：${t.message ?: "请查看诊断日志"}",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        when {
            state.loading -> {
                CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center),
                    color = Color.White,
                )
            }

            page == null -> {
                Column(
                    modifier = Modifier.align(Alignment.Center).padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = "页面不存在或已被删除",
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(12.dp))
                    TextButton(onClick = onBack) {
                        Text("返回", color = Color.White)
                    }
                }
            }

            else -> {
                FileImage(
                    file = displayFile,
                    contentDescription = if (showingProcessed) "成品图全屏预览" else "全分辨率原图预览",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit,
                    maxDimension = 2400,
                    placeholderColor = Color.Black,
                    indicatorColor = Color.White,
                )
            }
        }

        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(140.dp)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Black.copy(alpha = 0.74f), Color.Transparent),
                    ),
                ),
        )

        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "返回文档",
                    tint = Color.White,
                )
            }
            Spacer(Modifier.width(4.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (showingProcessed) "成品预览" else "原图预览",
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                )
                if (page != null) {
                    val subtitle = if (showingProcessed) {
                        "成品图 · ${page.filter.displayName()} · ${formatBytes(fileSize)}"
                    } else {
                        "${page.width} × ${page.height} px · ${formatBytes(fileSize)} · 原始全分辨率"
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.74f),
                    )
                }
            }
        }

        if (page != null) {
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth(),
                color = Color.Black.copy(alpha = 0.78f),
            ) {
                Column(
                    modifier = Modifier
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    if (state.ocrRunning) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = Color.White,
                            trackColor = Color.White.copy(alpha = 0.24f),
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "OCR 识别中：已完成 ${state.ocrCompleted}/${state.ocrTotal} 页" +
                                (if (state.ocrCurrentDisplayPage > 0) {
                                    "，当前第 ${state.ocrCurrentDisplayPage} 页"
                                } else {
                                    ""
                                }) +
                                "。返回或继续浏览不会被打断界面。",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.86f),
                        )
                        Spacer(Modifier.height(8.dp))
                    } else {
                        Text(
                            text = if (recognized) {
                                "此页已有 OCR 文字，可复制本页文字；重新裁剪或更换滤镜后旧结果会自动清除。"
                            } else {
                                "此页尚未识别文字；重新裁剪或更换滤镜后需要重新识别。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.78f),
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        FilledTonalButton(
                            onClick = { viewModel.recognizePage(pageId) },
                            enabled = !state.ocrRunning && !state.busy,
                            modifier = Modifier.weight(1f).height(44.dp),
                        ) {
                            Text(if (recognized) "重新识别本页" else "识别本页文字")
                        }
                        FilledTonalButton(
                            onClick = copyCurrent,
                            enabled = recognized && !state.ocrRunning,
                            modifier = Modifier.weight(1f).height(44.dp),
                        ) {
                            Text("复制本页文字")
                        }
                    }
                }
            }
        }
    }
}
