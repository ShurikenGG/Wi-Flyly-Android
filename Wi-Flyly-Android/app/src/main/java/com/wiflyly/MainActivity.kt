package com.wiflyly

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.wiflyly.net.Protocol
import com.wiflyly.service.TransferService
import com.wiflyly.ui.AppRoot
import com.wiflyly.ui.WiFlylyTheme
import com.wiflyly.ui.ensurePermissions

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { WiFlylyTheme { AppRoot() } }
        ensurePermissions(this) { TransferService.start(this) }
        connectFromLink(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        connectFromLink(intent)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        TransferService.start(this)
        Core.changed()
    }

    /** wiflyly://connect?h=<ip>&p=47820&fp=<fingerprint> from a QR code. */
    private fun connectFromLink(intent: Intent) {
        val uri = intent.data?.takeIf { it.scheme == "wiflyly" && it.host == "connect" } ?: return
        val host = uri.getQueryParameter("h") ?: return
        val port = uri.getQueryParameter("p")?.toIntOrNull() ?: Protocol.API_PORT
        Core.connectManual(host, port, uri.getQueryParameter("fp"))
    }
}
