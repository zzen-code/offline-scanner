package com.offlinescanner.app.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private sealed interface ImageLoadState {
    data object Loading : ImageLoadState
    data object Missing : ImageLoadState
    data object Failed : ImageLoadState
    data class Ready(val bitmap: Bitmap) : ImageLoadState
}

/**
 * 从应用私有文件异步加载采样 Bitmap；离开组合时释放 Bitmap，避免列表滚动造成泄漏。
 * 仅用于预览与缩略图，不参与拍照/保存，原始文件始终保持全分辨率。
 */
@Composable
fun FileImage(
    file: File?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    maxDimension: Int = 512,
    placeholderColor: Color = MaterialTheme.colorScheme.surfaceVariant,
    indicatorColor: Color = MaterialTheme.colorScheme.primary,
) {
    val state by produceState<ImageLoadState>(
        initialValue = ImageLoadState.Loading,
        key1 = file?.absolutePath,
        key2 = file?.lastModified(),
        key3 = maxDimension,
    ) {
        value = if (file == null) {
            ImageLoadState.Missing
        } else {
            withContext(Dispatchers.IO) {
                val decoded = runCatching { decodeSampledBitmap(file, maxDimension) }.getOrNull()
                if (decoded != null) ImageLoadState.Ready(decoded) else ImageLoadState.Failed
            }
        }
    }

    DisposableEffect(state) {
        val loaded = state as? ImageLoadState.Ready
        onDispose {
            val bitmap = loaded?.bitmap
            if (bitmap != null && !bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    Box(modifier = modifier.background(placeholderColor), contentAlignment = Alignment.Center) {
        when (val current = state) {
            ImageLoadState.Loading -> CircularProgressIndicator(
                modifier = Modifier.size(24.dp),
                color = indicatorColor,
                strokeWidth = 2.dp,
            )

            ImageLoadState.Missing -> Unit

            ImageLoadState.Failed -> Text(
                text = "无法预览",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            is ImageLoadState.Ready -> Image(
                bitmap = current.bitmap.asImageBitmap(),
                contentDescription = contentDescription,
                modifier = Modifier.fillMaxSize(),
                contentScale = contentScale,
            )
        }
    }
}

private fun decodeSampledBitmap(file: File, maxDimension: Int): Bitmap? {
    if (!file.isFile) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    val sourceWidth = bounds.outWidth
    val sourceHeight = bounds.outHeight
    if (sourceWidth <= 0 || sourceHeight <= 0) return null

    val target = maxDimension.coerceAtLeast(64)
    var sample = 1
    while (maxOf(sourceWidth, sourceHeight) / sample > target) {
        sample *= 2
    }

    var attempt = sample
    while (attempt <= 128) {
        try {
            val options = BitmapFactory.Options().apply {
                inSampleSize = attempt
                inScaled = false
                inPreferredConfig = if (target <= 512) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
            }
            return BitmapFactory.decodeFile(file.absolutePath, options)
        } catch (_: OutOfMemoryError) {
            attempt *= 2
        }
    }
    return null
}

/** 相机与全屏原图预览使用黑色背景时，强制系统栏图标为浅色；退出时恢复原状态。 */
@Composable
fun ForceDarkSystemBars() {
    val context = LocalContext.current
    val view = LocalView.current
    val activity = remember(context) { context.findActivity() }

    DisposableEffect(activity, view) {
        val window = activity?.window
        if (window == null) {
            onDispose { }
        } else {
            val controller = WindowCompat.getInsetsController(window, view)
            val oldLightStatus = controller.isAppearanceLightStatusBars
            val oldLightNav = controller.isAppearanceLightNavigationBars
            controller.isAppearanceLightStatusBars = false
            controller.isAppearanceLightNavigationBars = false
            onDispose {
                controller.isAppearanceLightStatusBars = oldLightStatus
                controller.isAppearanceLightNavigationBars = oldLightNav
            }
        }
    }
}

fun Context.findActivity(): Activity? {
    var current: Context = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

private val DOCUMENT_TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
private val LOG_TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")

fun formatDocumentTime(timestamp: Long): String =
    DOCUMENT_TIME_FORMATTER.format(Instant.ofEpochMilli(timestamp).atZone(ZoneId.systemDefault()))

fun formatLogTime(timestamp: Long): String =
    LOG_TIME_FORMATTER.format(Instant.ofEpochMilli(timestamp).atZone(ZoneId.systemDefault()))

fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(Locale.CHINA, "%.1f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format(Locale.CHINA, "%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}
