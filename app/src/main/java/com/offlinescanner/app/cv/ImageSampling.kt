package com.offlinescanner.app.cv

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File

/** 预览/缩略图/初检用的采样解码；全分辨率原图处理不走这里。 */
object ImageSampling {

    fun decodeSampledBitmap(
        file: File,
        maxDimension: Int,
        preferLowMemory: Boolean = maxDimension <= 512,
    ): Bitmap? {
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
                    inPreferredConfig = if (preferLowMemory) {
                        Bitmap.Config.RGB_565
                    } else {
                        Bitmap.Config.ARGB_8888
                    }
                }
                return BitmapFactory.decodeFile(file.absolutePath, options)
            } catch (_: OutOfMemoryError) {
                attempt *= 2
            }
        }
        return null
    }
}
