package com.offlinescanner.app.camera

import android.content.Context
import android.util.Size
import android.view.Surface
import androidx.camera.core.CameraSelector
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
import java.io.File

/**
 * CameraX 生命周期与绑定封装：
 * - Preview 只负责取景；
 * - ImageCapture 使用 CAPTURE_MODE_MAXIMIZE_QUALITY + HIGHEST_AVAILABLE_STRATEGY，拍照保存全分辨率 JPEG；
 * - 所有 CameraX 调用都在主线程执行。
 */
class CameraController(context: Context) {

    private val appContext = context.applicationContext
    private val mainExecutor = ContextCompat.getMainExecutor(appContext)

    // PreviewView 使用 Activity 的 Context 创建（Compose 的 LocalContext），避免无主题的 Application Context 带来的兼容问题。
    val previewView: PreviewView = PreviewView(context).apply {
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        scaleType = PreviewView.ScaleType.FILL_CENTER
    }

    private var imageCapture: ImageCapture? = null
    private var generation: Int = 0

    fun bind(
        lifecycleOwner: LifecycleOwner,
        lensFacing: Int,
        onReady: (Size?) -> Unit,
        onError: (Throwable) -> Unit,
    ) {
        val bindGeneration = ++generation
        val providerFuture = ProcessCameraProvider.getInstance(appContext)
        providerFuture.addListener({
            if (bindGeneration != generation) return@addListener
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

                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }

                val rotation = previewView.display?.rotation ?: Surface.ROTATION_0
                val capture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .setJpegQuality(95)
                    .setTargetRotation(rotation)
                    .setResolutionSelector(
                        ResolutionSelector.Builder()
                            // 文档拍摄优先 4:3 传感器原生比例；设备不支持时自动回退。
                            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                            // 选择设备可用的最高拍照分辨率。
                            .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                            .build(),
                    )
                    .build()

                provider.bindToLifecycle(lifecycleOwner, selector, preview, capture)
                imageCapture = capture
                onReady(capture.resolutionInfo?.resolution)
            } catch (t: Throwable) {
                imageCapture = null
                onError(t)
            }
        }, mainExecutor)
    }

    fun unbind() {
        generation++
        imageCapture = null
        val providerFuture = ProcessCameraProvider.getInstance(appContext)
        providerFuture.addListener({
            runCatching {
                if (providerFuture.isDone) providerFuture.get().unbindAll()
            }
        }, mainExecutor)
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
