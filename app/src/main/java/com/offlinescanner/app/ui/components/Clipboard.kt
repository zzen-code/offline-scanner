package com.offlinescanner.app.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context

/** 复制纯文本到系统剪贴板；系统剪贴板服务不可用时返回 false。 */
fun copyPlainText(context: Context, label: String, text: String): Boolean {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        ?: return false
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
    return true
}
