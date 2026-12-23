package com.offlinescanner.app.ui.camera

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.util.Size
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.offlinescanner.app.OfflineScannerApp
import com.offlinescanner.app.R
import com.offlinescanner.app.camera.CameraController
import com.offlinescanner.app.cv.OpenCvRuntime
import com.offlinescanner.app.cv.PreviewOverlayMapper
import com.offlinescanner.app.cv.PreviewScaleType
import com.offlinescanner.app.ui.components.ForceDarkSystemBars
import java.io.File

@Composable
fun CameraScreen(
    onClose: () -> Unit,
    onPageReady: (String, String) -> Unit,
    viewModel: CameraViewModel,
) {
    val context = LocalContext.current
    val app = remember(context) { context.applicationContext as OfflineScannerApp }
    ForceDarkSystemBars()

    var hasPermission by remember { mutableStateOf(hasCameraPermission(context)) }
    var requestedOnce by rememberSaveable { mutableStateOf(false) }
    var permissionDenied by rememberSaveable { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasPermission = granted
        permissionDenied = !granted
        if (granted) {
            app.diagnostics.info("Camera", "已获得相机权限")
        } else {
            app.diagnostics.warn("Camera", "未获得相机权限，无法拍照")
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasPermission = hasCameraPermission(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        if (!hasPermission && !requestedOnce) {
            requestedOnce = true
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is CameraViewModel.Event.Saved -> onPageReady(event.docId, event.pageId)
                is CameraViewModel.Event.Message -> snackbarHostState.showSnackbar(event.text)
            }
        }
    }

    if (hasPermission) {
        CameraContent(
            viewModel = viewModel,
            snackbarHostState = snackbarHostState,
            onClose = onClose,
        )
    } else {
        PermissionContent(
            permissionDenied = permissionDenied,
            onClose = onClose,
            onRequest = {
                permissionDenied = false
                permissionLauncher.launch(Manifest.permission.CAMERA)
            },
            onOpenSettings = {
                val intent = Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", context.packageName, null),
                )
                runCatching { context.startActivity(intent) }.onFailure { error ->
                    app.diagnostics.error("Camera", "打开应用系统设置失败", error)
                    Toast.makeText(context, "无法打开系统设置", Toast.LENGTH_SHORT).show()
                }
            },
        )
    }
}

@Composable
private fun CameraContent(
    viewModel: CameraViewModel,
    snackbarHostState: SnackbarHostState,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val app = remember(context) { context.applicationContext as OfflineScannerApp }
    val lifecycleOwner = LocalLifecycleOwner.current
    val controller = remember { CameraController(context, app.diagnostics, app.aiEdgeSegmenter) }
    val edgeState by controller.edgeState.collectAsStateWithLifecycle()
    val edgeAnalysisAvailable = remember { OpenCvRuntime.isReady() }
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    DisposableEffect(controller) {
        onDispose { controller.close() }
    }

    var lensFacing by rememberSaveable { mutableIntStateOf(CameraSelector.LENS_FACING_BACK) }
    var cameraReady by remember { mutableStateOf(false) }
    var cameraError by remember { mutableStateOf<String?>(null) }
    var bindAttempt by remember { mutableIntStateOf(0) }
    var captureResolution by remember { mutableStateOf<Size?>(null) }
    var captureInFlight by remember { mutableStateOf(false) }
    val busy = uiState.saving || captureInFlight

    // 保存入库期间禁止返回；拍照过程中允许离开，CameraController 会丢弃迟到回调并清理临时文件。
    BackHandler(enabled = uiState.saving) { }

    DisposableEffect(lifecycleOwner, lensFacing, bindAttempt) {
        cameraReady = false
        cameraError = null
        captureResolution = null
        controller.bind(
            lifecycleOwner = lifecycleOwner,
            lensFacing = lensFacing,
            onReady = { resolution ->
                captureResolution = resolution
                cameraReady = true
                cameraError = null
            },
            onError = { throwable ->
                cameraReady = false
                val rawMessage = throwable.message.orEmpty()
                cameraError = when {
                    "前置摄像头" in rawMessage -> "设备没有可用的前置摄像头"
                    "后置摄像头" in rawMessage -> "设备没有可用的后置摄像头"
                    else -> "请关闭占用相机的应用后重试"
                }
                app.diagnostics.error("Camera", "CameraX 绑定失败（lensFacing=$lensFacing）", throwable)
            },
        )
        onDispose { controller.unbind() }
    }

    val onShutter = {
        if (!busy && cameraReady) {
            val tempDir = File(context.cacheDir, "captures")
            try {
                if (!tempDir.exists()) tempDir.mkdirs()
                val tempFile = File.createTempFile("capture_", ".jpg", tempDir)
                captureInFlight = true
                try {
                    controller.takePhoto(
                        outputFile = tempFile,
                        onSaved = { savedFile ->
                            captureInFlight = false
                            viewModel.onImageCaptured(savedFile)
                        },
                        onError = { throwable ->
                            captureInFlight = false
                            viewModel.onCaptureError("拍照失败，请重试", throwable)
                        },
                    )
                } catch (t: Throwable) {
                    captureInFlight = false
                    tempFile.delete()
                    viewModel.onCaptureError("拍照失败，请重试", t)
                }
            } catch (t: Throwable) {
                captureInFlight = false
                viewModel.onCaptureError("无法创建临时照片文件", t)
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { controller.previewView },
            modifier = Modifier.fillMaxSize(),
        )

        // 实时找边叠加：只在 PreviewView 上画半透明轮廓，不参与也不保存拍照帧。
        Canvas(modifier = Modifier.fillMaxSize()) {
            val corners = edgeState.corners
            val frameAspect = edgeState.frameAspectRatio
            if (!uiState.saving && edgeState.found && corners != null && frameAspect != null) {
                val mapped = PreviewOverlayMapper.mapToView(
                    corners = corners,
                    frameAspectRatio = frameAspect,
                    viewWidth = size.width,
                    viewHeight = size.height,
                    scaleType = PreviewScaleType.FIT_CENTER,
                    mirroredHorizontally = lensFacing == CameraSelector.LENS_FACING_FRONT,
                )
                if (mapped != null) {
                    val path = Path()
                    mapped.forEachIndexed { index, point ->
                        if (index == 0) {
                            path.moveTo(point.x, point.y)
                        } else {
                            path.lineTo(point.x, point.y)
                        }
                    }
                    path.close()
                    drawPath(path, color = Color(0xFF69E6C1).copy(alpha = 0.13f))
                    drawPath(
                        path = path,
                        color = Color(0xFF9BFFE0),
                        style = Stroke(
                            width = 2.5.dp.toPx(),
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round,
                        ),
                    )
                    mapped.forEach { point ->
                        val center = Offset(point.x, point.y)
                        drawCircle(color = Color.White, radius = 4.5.dp.toPx(), center = center)
                        drawCircle(color = Color(0xFF0E5B4A), radius = 2.dp.toPx(), center = center)
                    }
                }
            }
        }

        // 顶部/底部渐变遮罩，保证白色控件在取景画面上可读。
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(150.dp)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Black.copy(alpha = 0.64f), Color.Transparent),
                    ),
                ),
        )
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(300.dp)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.84f)),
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
            IconButton(onClick = onClose, enabled = !uiState.saving) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "关闭相机",
                    tint = Color.White,
                )
            }
            Spacer(Modifier.weight(1f))
            Surface(
                shape = RoundedCornerShape(50),
                color = Color.Black.copy(alpha = 0.48f),
            ) {
                Text(
                    text = captureResolution?.let { "全分辨率 · ${it.width}×${it.height}" }
                        ?: "全分辨率 · 最高画质",
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.weight(1f))
            IconButton(
                onClick = {
                    if (!busy) {
                        lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                            CameraSelector.LENS_FACING_FRONT
                        } else {
                            CameraSelector.LENS_FACING_BACK
                        }
                    }
                },
                enabled = !busy,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_switch_camera),
                    contentDescription = "切换前后摄像头",
                    tint = Color.White,
                )
            }
        }

        if (!cameraReady && cameraError == null) {
            CircularProgressIndicator(
                modifier = Modifier.align(Alignment.Center),
                color = Color.White,
            )
        }

        cameraError?.let { message ->
            Surface(
                modifier = Modifier.align(Alignment.Center).padding(horizontal = 32.dp),
                shape = RoundedCornerShape(20.dp),
                color = Color.Black.copy(alpha = 0.62f),
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = "相机启动失败",
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.72f),
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(16.dp))
                    FilledTonalButton(onClick = { bindAttempt++ }) {
                        Text("重试")
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(start = 24.dp, end = 24.dp, bottom = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val hintText = when {
                !edgeAnalysisAvailable -> "实时找边不可用 · 拍摄后可手动裁剪"
                edgeState.found -> "已框选文档 · 拍摄后仍可手动微调四角"
                else -> "让文档尽量占满取景框，边缘清晰"
            }
            Text(
                text = hintText,
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.74f),
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(18.dp))
            Box(
                modifier = Modifier
                    .size(86.dp)
                    .clip(CircleShape)
                    .border(4.dp, Color.White, CircleShape)
                    .padding(7.dp)
                    .clip(CircleShape)
                    .background(
                        if (cameraReady && !busy) Color.White else Color.White.copy(alpha = 0.42f),
                    )
                    .clickable(
                        enabled = cameraReady && !busy,
                        onClickLabel = "拍照",
                        role = Role.Button,
                        onClick = onShutter,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (captureInFlight || uiState.saving) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(30.dp),
                        color = Color(0xFF0E5B4A),
                        strokeWidth = 3.dp,
                    )
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(start = 16.dp, end = 16.dp, bottom = 150.dp),
        )

        if (uiState.saving) {
            Box(
                modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.5f)),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 6.dp,
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 26.dp, vertical = 22.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(30.dp), strokeWidth = 3.dp)
                        Spacer(Modifier.height(14.dp))
                        Text(
                            text = "正在保存全分辨率原图…",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "按 Exif 方向矫正后写入本地",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionContent(
    permissionDenied: Boolean,
    onClose: () -> Unit,
    onRequest: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        IconButton(
            onClick = onClose,
            modifier = Modifier.align(Alignment.TopStart).padding(4.dp),
        ) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = "关闭相机",
                tint = Color.White,
            )
        }
        Column(
            modifier = Modifier.align(Alignment.Center).padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Surface(
                modifier = Modifier.size(112.dp),
                shape = CircleShape,
                color = Color.White.copy(alpha = 0.1f),
            ) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        painter = painterResource(R.drawable.ic_camera_alt),
                        contentDescription = null,
                        modifier = Modifier.size(56.dp),
                        tint = Color.White,
                    )
                }
            }
            Spacer(Modifier.height(24.dp))
            Text(
                text = "需要相机权限",
                style = MaterialTheme.typography.headlineSmall,
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = if (permissionDenied) {
                    "未获得相机权限。你仍可从相册导入固定测试图；授权后即可使用全分辨率拍照。"
                } else {
                    "相机权限仅用于拍摄文档，照片只保存在本机，不会上传。"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.72f),
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(26.dp))
            Button(
                onClick = onRequest,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
            ) {
                Text("授权相机")
            }
            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = onOpenSettings,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.4f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
            ) {
                Text("打开系统设置")
            }
        }
    }
}

private fun hasCameraPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
