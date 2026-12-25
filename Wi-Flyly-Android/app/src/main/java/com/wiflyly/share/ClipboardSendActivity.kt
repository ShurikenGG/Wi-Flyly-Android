package com.wiflyly.share

import android.app.Activity
import android.content.ClipboardManager
import com.wiflyly.Core
import com.wiflyly.service.TransferService

/** Invisible activity. Android only allows clipboard reads while an app has focus. */
class ClipboardSendActivity : Activity() {
    private var sent = false

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || sent) return
        sent = true
        val clip = getSystemService(ClipboardManager::class.java).primaryClip
        val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        runCatching { TransferService.start(this) }
        Core.engine.sendClipboard(text)
        finish()
    }
}
