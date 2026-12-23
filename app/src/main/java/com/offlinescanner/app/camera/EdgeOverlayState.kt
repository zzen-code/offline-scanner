package com.offlinescanner.app.camera

import com.offlinescanner.app.data.NormalizedPoint

/** 实时找边结果：角点相对“正向分析帧”归一化，frameAspectRatio 为该帧的宽/高。 */
data class EdgeOverlayState(
    val corners: List<NormalizedPoint>? = null,
    val frameAspectRatio: Float? = null,
    val lastDetectionMs: Long = 0L,
    val found: Boolean = false,
)
