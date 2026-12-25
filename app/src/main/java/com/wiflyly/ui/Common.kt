package com.wiflyly.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.wiflyly.Core

/** Changes whenever Core reports new state, which recomposes every reader. */
@Composable
fun rememberTick(): Int {
    var tick by remember { mutableIntStateOf(0) }
    DisposableEffect(Unit) {
        val listener: () -> Unit = { tick++ }
        Core.addListener(listener)
        tick++
        onDispose { Core.removeListener(listener) }
    }
    return tick
}

@Composable
fun PromptDialog(tick: Int) {
    val prompt = if (tick >= 0) Core.prompts.firstOrNull() else null
    if (prompt == null) return
    key(prompt.id) {
        var trust by remember { mutableStateOf(false) }
        val pairing = prompt.code != null
        AlertDialog(
            onDismissRequest = {},
            title = { Text(prompt.peerName) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(prompt.detail)
                    prompt.code?.let { CodeTiles(it) }
                    if (pairing) Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = trust, onCheckedChange = { trust = it })
                        Text("Trust this device")
                    }
                }
            },
            confirmButton = {
                Button(onClick = { Core.answer(prompt.id, true, trust) }) { Text(if (pairing) "Match" else "Accept") }
            },
            dismissButton = {
                TextButton(onClick = { Core.answer(prompt.id, false, false) }) { Text(if (pairing) "Cancel" else "Decline") }
            }
        )
    }
}

@Composable
private fun CodeTiles(code: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        code.forEach { digit ->
            Text(
                digit.toString(), fontSize = 40.sp, fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.secondaryContainer)
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            )
        }
    }
}

@Composable
fun QrCode(content: String) {
    val image = remember(content) {
        val size = 512
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size)
        val pixels = IntArray(size * size) { if (matrix[it % size, it / size]) -0x1000000 else -0x1 }
        Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
    Image(image, contentDescription = "QR code for the web page", modifier = Modifier.size(220.dp))
}
