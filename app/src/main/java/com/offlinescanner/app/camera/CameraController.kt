package com.offlinescanner.app.camera

import android.content.Context
import android.util.Size
import android.view.Surface
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.offlinescanner.app.cv.EdgeSegmenter
import com.offlinescanner.app.debug.DiagnosticsLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.concurrent.Executors

/**
 * CameraX 生命周期与绑定封装：
 * - Preview 只负责取景；
 * - ImageCapture 继续使用 CAPTURE_MODE_MAXIMIZE_QUALITY + HIGHEST_AVAILABLE_STRATEGY，保持全分辨率拍照路径；
 * - ImageAnalysis 仅以低分辨率、KEEP_ONLY_LATEST 做实时找边，不保存任何分析帧。
 * 所有 CameraX 调用都在主线程执行。
 */
class CameraController(
    context: Context,
    private val diagnostics: DiagnosticsLog,
    private val segmenter: EdgeSegmenter? = null,
) {

    private val appContext = context.applicationContext
    private val mainExecutor = ContextCompat.getMainExecutor(appContext)
    private val analysisExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "offline-doc-edge").apply { isDaemon = true }
    }

    // PreviewView 使用 Activity 的 Context 创建（Compose 的 LocalContext），避免无主题的 Application Context 带来的兼容问题。
    val previewView: PreviewView = PreviewView(context).apply {
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        // 完整显示 4:3 取景画面，视图比例不一致时留黑边，不再中心裁剪放大。
        scaleType = PreviewView.ScaleType.FIT_CENTER
    }

    private val _edgeState = MutableStateFlow(EdgeOverlayState())
    val edgeState: StateFlow<EdgeOverlayState> = _edgeState.asStateFlow()

    private var imageCapture: ImageCapture? = null
    private var imageAnalysis: ImageAnalysis? = null
    private var generation: Int = 0

    fun bind(
        lifecycleOwner: LifecycleOwner,
        lensFacing: Int,
        onReady: (Size?) -> Unit,
        onError: (Throwable) -> Unit,
    ) {
        val bindGeneration = ++generation
        imageCapture = null
        imageAnalysis?.clearAnalyzer()
        imageAnalysis = null
        _edgeState.value = EdgeOverlayState()

        val providerFuture = ProcessCameraProvider.getInstance(appContext)
        providerFuture.addListener({
            if (bindGeneration != generation) return@addListener
            var analysisUseCase: ImageAnalysis? = null
            try {
                val provider = providerFuture.get()
                provider.unbindAll()

                val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
                if (!provider.hasCamera(selector)) {
                    throw IllegalStateException(
                        if (lensFacing == CameraSelector.LENS_FACING_FRONT) {
                            "设备没有可用的前置摄像头"
                        } else {
                            "设备没有可用的后置摄像头"
                        },
                    )
                }

                val rotation = previewView.display?.rotation ?: Surface.ROTATION_0
                val previewResolutionSelector = ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .build()
                val preview = Preview.Builder()
                    .setResolutionSelector(previewResolutionSelector)
                    .build()
                    .also { it.setSurfaceProvider(previewView.surfaceProvider) }

                val capture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .setJpegQuality(95)
                    .setTargetRotation(rotation)
                    .setResolutionSelector(
                        ResolutionSelector.Builder()
                            // 文档拍摄优先 4:3 传感器原生比例；设备不支持时自动回退。
                            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                            // 选择设备可用的最高拍照分辨率（保持阶段一全分辨率拍照配置）。
                            .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                            .build(),
                    )
                    .build()

                // 分析流固定 4:3、目标约 960×720，与 Preview 的 4:3 一致，便于叠加框坐标映射。
                val analysisSelector = ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            Size(960, 720),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                        ),
                    )
                    .build()
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setResolutionSelector(analysisSelector)
                    .setTargetRotation(rotation)
                    .build()
                analysisUseCase = analysis
                analysis.setAnalyzer(
                    analysisExecutor,
                    DocumentFrameAnalyzer(
                        diagnostics = diagnostics,
                        segmenter = segmenter,
                        onResult = { result, aspectRatio ->
                            mainExecutor.execute {
                                if (bindGeneration == generation) {
                                    _edgeState.value = EdgeOverlayState(
                                        corners = result.corners,
                                        frameAspectRatio = aspectRatio,
                                        lastDetectionMs = result.durationMs,
                                        found = result.corners != null,
                                    )
                                }
                            }
                        },
                    ),
                )

                val camera = provider.bindToLifecycle(lifecycleOwner, selector, preview, capture, analysis)
                // 明确回到 1x 默认视野，避免任何历史/厂商默认变焦导致画面放大。
                camera.cameraControl.setLinearZoom(0f)
                imageCapture = capture
                imageAnalysis = analysis
                diagnostics.info(
                    "Camera",
                    "CameraX 绑定成功：Preview scaleType=FIT_CENTER，linearZoom=0f，" +
                        "ImageCapture=${capture.resolutionInfo?.resolution ?: "待定"}",
                )
                onReady(capture.resolutionInfo?.resolution)
            } catch (t: Throwable) {
                analysisUseCase?.clearAnalyzer()
                imageCapture = null
                imageAnalysis = null
                _edgeState.value = EdgeOverlayState()
                onError(t)
            }
        }, mainExecutor)
    }

    fun unbind() {
        generation++
        imageCapture = null
        imageAnalysis?.clearAnalyzer()
        imageAnalysis = null
        _edgeState.value = EdgeOverlayState()
        val providerFuture = ProcessCameraProvider.getInstance(appContext)
        providerFuture.addListener({
            runCatching {
                if (providerFuture.isDone) providerFuture.get().unbindAll()
            }
        }, mainExecutor)
    }

    /** 页面销毁时调用，除了解绑 CameraX 还释放分析线程。 */
    fun close() {
        unbind()
        analysisExecutor.shutdownNow()
    }

    fun currentCaptureResolution(): Size? = imageCapture?.resolutionInfo?.resolution

    /**
     * 输出到临时文件，由调用方完成 Exif 矫正后再入库。
     * 如果页面已经销毁/切换镜头，迟到的回调会被丢弃并清理临时文件。
     */
    fun takePhoto(
        outputFile: File,
        onSaved: (File) -> Unit,
        onError: (Throwable) -> Unit,
    ) {
        val capture = imageCapture
        if (capture == null) {
            outputFile.delete()
            onError(IllegalStateException("相机尚未就绪"))
            return
        }
        val captureGeneration = generation
        capture.targetRotation = previewView.display?.rotation ?: Surface.ROTATION_0
        val options = ImageCapture.OutputFileOptions.Builder(outputFile).build()
        capture.takePicture(
            options,
            mainExecutor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    if (captureGeneration != generation) {
                        outputFile.delete()
                        return
                    }
                    onSaved(outputFile)
                }

                override fun onError(exception: ImageCaptureException) {
                    outputFile.delete()
                    if (captureGeneration == generation) {
                        onError(exception)
                    }
                }
            },
        )
    }
}
