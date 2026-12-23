package com.offlinescanner.app.ui.crop

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.offlinescanner.app.cv.DocumentGeometry
import com.offlinescanner.app.cv.ImageSampling
import com.offlinescanner.app.data.FilterType
import com.offlinescanner.app.data.NormalizedPoint
import com.offlinescanner.app.data.defaultPageCorners
import com.offlinescanner.app.data.displayName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.min
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CropScreen(
    onDone: () -> Unit,
    onCancel: () -> Unit,
    viewModel: CropViewModel,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is CropViewModel.Event.Message -> snackbarHostState.showSnackbar(event.text)
                CropViewModel.Event.Saved -> onDone()
            }
        }
    }

    BackHandler(enabled = true) {
        if (!state.saving) onCancel()
    }

    val page = state.page
    val rawFile = state.rawFile
    val loadError = state.loadError
    val previewError = state.previewError
    val validQuad = DocumentGeometry.isValidQuad(state.corners)
    val canSave = !state.loading && loadError == null && !state.saving && page != null && validQuad

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("裁剪与滤镜") },
                navigationIcon = {
                    IconButton(onClick = onCancel, enabled = !state.saving) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回",
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
        bottomBar = {
            if (!state.loading && loadError == null) {
                CropBottomBar(
                    saving = state.saving,
                    enabled = canSave,
                    hint = if (!validQuad) "四角连线交叉或裁剪区域过小，请调整角点" else null,
                    onSave = viewModel::save,
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            when {
                state.loading -> CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))

                loadError != null -> {
                    Column(
                        modifier = Modifier.align(Alignment.Center).padding(32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = "无法加载裁剪页面",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = loadError,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(20.dp))
                        Button(onClick = onCancel) { Text("返回") }
                    }
                }

                page != null && rawFile != null -> {
                    val previewBitmap = state.previewBitmap

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 20.dp),
                    ) {
                        Text(
                            text = when (state.autoDetected) {
                                true -> "已自动识别文档边缘，可拖动四角微调"
                                false -> "未识别到完整文档，已使用整页四角，请手动拖动调整"
                                null -> "按已保存的裁剪角点继续编辑"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "原图 ${state.rawWidth} × ${state.rawHeight} px · 编辑区使用采样预览，保存时始终使用全分辨率原图",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(12.dp))

                        CropEditor(
                            rawFile = rawFile,
                            corners = state.corners,
                            enabled = !state.saving,
                            onCornersChanged = viewModel::onCornersChanged,
                        )
                        Spacer(Modifier.height(16.dp))

                        Text(
                            text = "滤镜",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(8.dp))
                        FilterSelector(
                            selected = state.filter,
                            enabled = !state.saving,
                            onSelected = viewModel::onFilterSelected,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = filterDescription(state.filter),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(16.dp))

                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(18.dp),
                            color = MaterialTheme.colorScheme.surface,
                            tonalElevation = 1.dp,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "滤镜效果预览",
                                        modifier = Modifier.weight(1f),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    if (state.previewBusy) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(18.dp),
                                            strokeWidth = 2.dp,
                                        )
                                    } else if (previewBitmap != null) {
                                        Text(
                                            text = "${state.previewWidth} × ${state.previewHeight} px",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                Spacer(Modifier.height(8.dp))
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(210.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(Color(0xFF111412)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    when {
                                        previewBitmap != null -> Image(
                                            bitmap = previewBitmap.asImageBitmap(),
                                            contentDescription = "当前裁剪与滤镜效果预览",
                                            modifier = Modifier.fillMaxSize(),
                                            contentScale = ContentScale.Fit,
                                        )

                                        state.previewBusy -> CircularProgressIndicator(
                                            modifier = Modifier.size(28.dp),
                                            color = Color.White,
                                            strokeWidth = 2.5.dp,
                                        )

                                        previewError != null -> Text(
                                            text = previewError,
                                            modifier = Modifier.padding(horizontal = 20.dp),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Color.White.copy(alpha = 0.8f),
                                            textAlign = TextAlign.Center,
                                        )

                                        else -> Text(
                                            text = "拖动角点或选择滤镜后生成预览",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Color.White.copy(alpha = 0.65f),
                                        )
                                    }
                                }
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    text = "预览会按最新角点和滤镜自动刷新（长边最高 1600px）；保存时从 ${page.width} × ${page.height} px 原图生成 JPEG 95 成品。",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FilterSelector(
    selected: FilterType,
    enabled: Boolean,
    onSelected: (FilterType) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterType.values().forEach { filter ->
            val isSelected = filter == selected
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(50))
                    .clickable(enabled = enabled) { onSelected(filter) },
                shape = RoundedCornerShape(50),
                color = if (isSelected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                },
                border = if (isSelected) {
                    null
                } else {
                    BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                },
            ) {
                Text(
                    text = filter.displayName(),
                    modifier = Modifier.padding(vertical = 10.dp),
                    style = MaterialTheme.typography.labelLarge,
                    color = if (isSelected) {
                        MaterialTheme.colorScheme.onPrimary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

private fun filterDescription(filter: FilterType): String = when (filter) {
    FilterType.ORIGINAL -> "原图：仅做透视拉平，保留真实颜色与纸面质感"
    FilterType.ENHANCE -> "增亮增强：限增益去阴影 + 分位色阶推白纸面 + 保边去噪 + 轻微亮度锐化，保留彩色印章并降低噪点"
    FilterType.BLACK_WHITE -> "黑白文档：去阴影/色阶后使用大窗口自适应阈值，减少白底黑点与断笔"
}

@Composable
private fun CropBottomBar(
    saving: Boolean,
    enabled: Boolean,
    hint: String?,
    onSave: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 3.dp,
        shadowElevation = 10.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (hint != null) {
                Text(
                    text = hint,
                    modifier = Modifier.padding(bottom = 8.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Button(
                onClick = onSave,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(16.dp),
            ) {
                if (saving) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = MaterialTheme.colorScheme.onPrimary,
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.size(10.dp))
                }
                Text(if (saving) "正在生成全分辨率成品图…" else "保存成品图")
            }
        }
    }
}

private sealed interface EditorBitmapState {
    data object Loading : EditorBitmapState
    data object Failed : EditorBitmapState
    data class Ready(val bitmap: Bitmap) : EditorBitmapState
}

@Composable
private fun CropEditor(
    rawFile: File,
    corners: List<NormalizedPoint>,
    enabled: Boolean,
    onCornersChanged: (List<NormalizedPoint>) -> Unit,
) {
    val imageState by produceState<EditorBitmapState>(
        initialValue = EditorBitmapState.Loading,
        key1 = rawFile.absolutePath,
        key2 = rawFile.lastModified(),
    ) {
        value = withContext(Dispatchers.IO) {
            val bitmap = runCatching {
                ImageSampling.decodeSampledBitmap(
                    file = rawFile,
                    maxDimension = 1600,
                    preferLowMemory = false,
                )
            }.getOrNull()
            if (bitmap != null) EditorBitmapState.Ready(bitmap) else EditorBitmapState.Failed
        }
    }
    DisposableEffect(imageState) {
        val ready = imageState as? EditorBitmapState.Ready
        onDispose {
            if (ready != null && !ready.bitmap.isRecycled) {
                ready.bitmap.recycle()
            }
        }
    }

    val density = LocalDensity.current
    val paddingPx = with(density) { 14.dp.toPx() }
    val hitRadiusPx = with(density) { 34.dp.toPx() }
    val latestCorners by rememberUpdatedState(corners)
    val latestOnCornersChanged by rememberUpdatedState(onCornersChanged)
    var activeCorner by remember { mutableStateOf<Int?>(null) }

    val readyBitmap = (imageState as? EditorBitmapState.Ready)?.bitmap
    val editorImageBitmap = remember(readyBitmap) { readyBitmap?.asImageBitmap() }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(340.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(Color(0xFF111412))
            .semantics { contentDescription = "裁剪编辑区，可拖动四个角点" },
        contentAlignment = Alignment.Center,
    ) {
        when {
            readyBitmap == null && imageState is EditorBitmapState.Failed -> {
                Text(
                    text = "无法加载编辑预览",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.75f),
                )
            }

            readyBitmap == null || editorImageBitmap == null -> {
                CircularProgressIndicator(
                    modifier = Modifier.size(28.dp),
                    color = Color.White,
                    strokeWidth = 2.5.dp,
                )
            }

            else -> {
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(readyBitmap, enabled) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                if (!enabled) return@awaitEachGesture
                                val rect = fitImageRect(
                                    containerWidth = size.width.toFloat(),
                                    containerHeight = size.height.toFloat(),
                                    imageWidth = readyBitmap.width,
                                    imageHeight = readyBitmap.height,
                                    paddingPx = paddingPx,
                                )
                                val cornerIndex = nearestCornerIndex(
                                    corners = latestCorners,
                                    rect = rect,
                                    touch = down.position,
                                    maxDistance = hitRadiusPx,
                                ) ?: return@awaitEachGesture
                                activeCorner = cornerIndex
                                try {
                                    drag(down.id) { change ->
                                        change.consume()
                                        val normalized = NormalizedPoint(
                                            x = ((change.position.x - rect.left) / rect.width).coerceIn(0f, 1f),
                                            y = ((change.position.y - rect.top) / rect.height).coerceIn(0f, 1f),
                                        )
                                        val updated = latestCorners.toMutableList()
                                        updated[cornerIndex] = normalized
                                        latestOnCornersChanged(updated)
                                    }
                                } finally {
                                    activeCorner = null
                                }
                            }
                        },
                ) {
                    val rect = fitImageRect(
                        containerWidth = size.width,
                        containerHeight = size.height,
                        imageWidth = readyBitmap.width,
                        imageHeight = readyBitmap.height,
                        paddingPx = paddingPx,
                    )
                    val imageBitmap = editorImageBitmap
                    drawImage(
                        image = imageBitmap,
                        srcOffset = IntOffset.Zero,
                        srcSize = IntSize(imageBitmap.width, imageBitmap.height),
                        dstOffset = IntOffset(rect.left.roundToInt(), rect.top.roundToInt()),
                        dstSize = IntSize(rect.width.roundToInt(), rect.height.roundToInt()),
                        filterQuality = FilterQuality.Medium,
                    )

                    val mapped = corners.map { point ->
                        Offset(
                            x = rect.left + point.x * rect.width,
                            y = rect.top + point.y * rect.height,
                        )
                    }
                    val polygon = Path().apply {
                        mapped.forEachIndexed { index, point ->
                            if (index == 0) moveTo(point.x, point.y) else lineTo(point.x, point.y)
                        }
                        close()
                    }

                    // 裁剪区域外压暗，让用户清楚最终会保留哪一块。
                    val mask = Path().apply {
                        fillType = PathFillType.EvenOdd
                        addRect(rect)
                        addPath(polygon)
                    }
                    drawPath(mask, Color.Black.copy(alpha = 0.56f))
                    drawPath(
                        path = polygon,
                        color = Color(0xFF8FF5D7),
                        style = Stroke(
                            width = 2.5.dp.toPx(),
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round,
                        ),
                    )

                    mapped.forEachIndexed { index, point ->
                        val dragging = activeCorner == index
                        drawCircle(
                            color = Color.Black.copy(alpha = 0.55f),
                            radius = (if (dragging) 17.dp else 13.dp).toPx(),
                            center = point,
                        )
                        drawCircle(
                            color = if (dragging) Color(0xFFFFC857) else Color.White,
                            radius = (if (dragging) 12.dp else 9.dp).toPx(),
                            center = point,
                        )
                        drawCircle(
                            color = Color(0xFF0E5B4A),
                            radius = 3.dp.toPx(),
                            center = point,
                        )
                    }

                    // 拖拽时在远离手指的一侧显示局部放大镜，避免手指遮住纸角。
                    activeCorner?.let { index ->
                        if (index in corners.indices && index in mapped.indices) {
                            val normalized = corners[index]
                            val loupeRadius = 46.dp.toPx()
                            val loupeMargin = 14.dp.toPx()
                            val loupeCenter = Offset(
                                x = if (normalized.x > 0.5f) {
                                    size.width - loupeRadius - loupeMargin
                                } else {
                                    loupeRadius + loupeMargin
                                },
                                y = loupeRadius + loupeMargin,
                            )
                            val loupeRect = Rect(
                                left = loupeCenter.x - loupeRadius,
                                top = loupeCenter.y - loupeRadius,
                                right = loupeCenter.x + loupeRadius,
                                bottom = loupeCenter.y + loupeRadius,
                            )
                            val maxSourceSide = min(readyBitmap.width, readyBitmap.height)
                            val sourceSide = (maxSourceSide * 0.18f).roundToInt()
                                .coerceIn(1, maxSourceSide)
                                .coerceAtLeast(minOf(16, maxSourceSide))
                            val sourceLeft = (normalized.x * readyBitmap.width - sourceSide / 2f)
                                .roundToInt()
                                .coerceIn(0, (readyBitmap.width - sourceSide).coerceAtLeast(0))
                            val sourceTop = (normalized.y * readyBitmap.height - sourceSide / 2f)
                                .roundToInt()
                                .coerceIn(0, (readyBitmap.height - sourceSide).coerceAtLeast(0))
                            clipPath(Path().apply { addOval(loupeRect) }) {
                                drawImage(
                                    image = editorImageBitmap,
                                    srcOffset = IntOffset(sourceLeft, sourceTop),
                                    srcSize = IntSize(sourceSide, sourceSide),
                                    dstOffset = IntOffset(
                                        (loupeCenter.x - loupeRadius).roundToInt(),
                                        (loupeCenter.y - loupeRadius).roundToInt(),
                                    ),
                                    dstSize = IntSize(
                                        (loupeRadius * 2f).roundToInt(),
                                        (loupeRadius * 2f).roundToInt(),
                                    ),
                                    filterQuality = FilterQuality.High,
                                )
                            }
                            drawCircle(
                                color = Color(0xFF9BFFE0),
                                radius = loupeRadius,
                                center = loupeCenter,
                                style = Stroke(width = 2.dp.toPx()),
                            )
                            val crossHalf = 12.dp.toPx()
                            drawLine(
                                color = Color(0xFFFFC857),
                                start = Offset(loupeCenter.x - crossHalf, loupeCenter.y),
                                end = Offset(loupeCenter.x + crossHalf, loupeCenter.y),
                                strokeWidth = 2.dp.toPx(),
                            )
                            drawLine(
                                color = Color(0xFFFFC857),
                                start = Offset(loupeCenter.x, loupeCenter.y - crossHalf),
                                end = Offset(loupeCenter.x, loupeCenter.y + crossHalf),
                                strokeWidth = 2.dp.toPx(),
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun fitImageRect(
    containerWidth: Float,
    containerHeight: Float,
    imageWidth: Int,
    imageHeight: Int,
    paddingPx: Float,
): Rect {
    val availableWidth = (containerWidth - paddingPx * 2f).coerceAtLeast(1f)
    val availableHeight = (containerHeight - paddingPx * 2f).coerceAtLeast(1f)
    val scale = min(availableWidth / imageWidth.toFloat(), availableHeight / imageHeight.toFloat())
    val width = imageWidth.toFloat() * scale
    val height = imageHeight.toFloat() * scale
    val left = (containerWidth - width) / 2f
    val top = (containerHeight - height) / 2f
    return Rect(left = left, top = top, right = left + width, bottom = top + height)
}

private fun nearestCornerIndex(
    corners: List<NormalizedPoint>,
    rect: Rect,
    touch: Offset,
    maxDistance: Float,
): Int? {
    var bestIndex: Int? = null
    var bestDistanceSquared = maxDistance * maxDistance
    corners.forEachIndexed { index, point ->
        val x = rect.left + point.x * rect.width
        val y = rect.top + point.y * rect.height
        val dx = touch.x - x
        val dy = touch.y - y
        val distanceSquared = dx * dx + dy * dy
        if (distanceSquared <= bestDistanceSquared) {
            bestDistanceSquared = distanceSquared
            bestIndex = index
        }
    }
    return bestIndex
}
