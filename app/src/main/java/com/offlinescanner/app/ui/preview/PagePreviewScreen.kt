package com.offlinescanner.app.ui.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.offlinescanner.app.data.displayName
import com.offlinescanner.app.ui.components.FileImage
import com.offlinescanner.app.ui.components.ForceDarkSystemBars
import com.offlinescanner.app.ui.components.formatBytes

@Composable
fun PagePreviewScreen(
    pageId: String,
    onBack: () -> Unit,
    viewModel: DocumentViewModel,
) {
    ForceDarkSystemBars()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val page = state.document?.pages?.firstOrNull { it.id == pageId }
    val displayFile = remember(page?.processedFile, page?.rawFile) {
        page?.let { viewModel.displayFileFor(it) }
    }
    val fileSize = remember(displayFile?.absolutePath, displayFile?.lastModified()) {
        if (displayFile != null && displayFile.isFile) displayFile.length() else 0L
    }
    val showingProcessed = page?.processedFile != null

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
    }
}
