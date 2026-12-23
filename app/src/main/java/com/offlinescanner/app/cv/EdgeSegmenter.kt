package com.offlinescanner.app.cv

import android.graphics.Bitmap
import com.offlinescanner.app.data.NormalizedPoint

data class EdgeSegmentResult(
    val corners: List<NormalizedPoint>?,
    val durationMs: Long,
    val strategy: String? = null,
    val detail: String? = null,
    /** 模型不可用（未加载/已禁用）时为 false，不把它算作一次 AI 兜底。 */
    val attempted: Boolean = true,
)

/**
 * 轻量 AI 找边模型的统一接口。返回 null 四角表示本帧没有可接受的四边形，
 * 调用方必须回退到阶段 2.5 的多策略 OpenCV 检测。
 */
interface EdgeSegmenter {
    fun detect(bitmap: Bitmap): EdgeSegmentResult
}
