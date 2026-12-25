package com.wiflyly.share

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.wiflyly.Core
import com.wiflyly.service.TransferService
import com.wiflyly.ui.ShareScreen
import com.wiflyly.ui.WiFlylyTheme
import com.wiflyly.ui.ensurePermissions

class ShareReceiverActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uris = sharedUris(intent)
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)
        if (uris.isEmpty() && text.isNullOrEmpty()) return finish()
        ensurePermissions(this) { TransferService.start(this) }
        setContent {
            WiFlylyTheme {
                ShareScreen(
                    summary = if (uris.isEmpty()) "Send text" else "Send ${uris.size} file(s)",
                    onPick = { peerId ->
                        if (uris.isEmpty()) Core.engine.sendClipboard(text.orEmpty(), peerId)
                        else TransferService.send(this, peerId, uris)
                        finish()
                    },
                    onClose = { finish() }
                )
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun sharedUris(intent: Intent): List<Uri> {
        val list: List<Uri?> = when (intent.action) {
            Intent.ACTION_SEND ->
                listOf(if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else intent.getParcelableExtra(Intent.EXTRA_STREAM))
            Intent.ACTION_SEND_MULTIPLE ->
                (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)).orEmpty()
            else -> emptyList()
        }
        // Only content URIs: a file path from another app could point at our private data.
        return list.filterNotNull().filter { it.scheme == "content" }
    }
}
