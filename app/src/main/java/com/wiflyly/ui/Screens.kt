package com.wiflyly.ui

import android.app.DownloadManager
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings as SystemSettings
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.wiflyly.Core
import com.wiflyly.R
import com.wiflyly.net.Peer
import com.wiflyly.net.Protocol
import com.wiflyly.service.TransferService
import com.wiflyly.transfer.TransferView

private val tabs = listOf(
    "Devices" to R.drawable.ic_devices, "Transfers" to R.drawable.ic_send,
    "Browser" to R.drawable.ic_web, "Settings" to R.drawable.ic_settings)

@Composable
fun AppRoot() {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val tick = rememberTick()
    Scaffold(bottomBar = {
        NavigationBar {
            tabs.forEachIndexed { i, (label, icon) ->
                NavigationBarItem(selected = tab == i, onClick = { tab = i },
                    icon = { Icon(painterResource(icon), contentDescription = null) }, label = { Text(label) })
            }
        }
    }) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(tabs[tab].first, style = MaterialTheme.typography.headlineMedium)
            when (tab) {
                0 -> Devices(tick)
                1 -> Transfers(tick)
                2 -> Browser(tick)
                else -> SettingsTab(tick)
            }
        }
    }
    PromptDialog(tick)
}

@Composable
private fun Panel(content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

@Composable
private fun Toggle(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = value, onCheckedChange = onChange)
    }
}

private fun peers(tick: Int): List<Peer> = if (tick < 0) emptyList() else
    (Core.discovery.peers() + Core.trust.all().mapNotNull { Core.address(it.id) }).distinctBy { it.id }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Devices(tick: Int) {
    val context = LocalContext.current
    var target by rememberSaveable { mutableStateOf("") }
    var address by rememberSaveable { mutableStateOf("") }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        TransferService.send(context, target, it)
    }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
        if (it != null) TransferService.send(context, target, listOf(it), folder = true)
    }
    Toggle("Ready to receive", tick >= 0 && Core.running) {
        if (it) ensurePermissions(context as android.app.Activity) { TransferService.start(context) }
        else TransferService.stop(context)
    }
    if (!hasLocalNetwork(context)) Panel {
        Text("Wi-Flyly needs local network access to find and reach devices.")
        Button(onClick = {
            context.startActivity(Intent(SystemSettings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null)))
        }) { Text("Open app settings") }
    }
    Core.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    val list = peers(tick)
    if (list.isEmpty()) Text("No devices yet. Put both devices on the same Wi-Fi or hotspot and open Wi-Flyly on each.")
    list.forEach { peer ->
        val paired = Core.trust.isPaired(peer.id)
        Panel {
            Text(peer.name, style = MaterialTheme.typography.titleMedium)
            Text("${peer.os.ifEmpty { "device" }} at ${peer.host}" + if (Core.trust.isTrusted(peer.id)) ", trusted" else "")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!paired) Button(onClick = { Core.pairing.pair(peer) }) { Text("Pair") } else {
                    Button(onClick = { target = peer.id; files.launch(arrayOf("*/*")) }) { Text("Send files") }
                    OutlinedButton(onClick = { target = peer.id; folder.launch(null) }) { Text("Send folder") }
                    OutlinedButton(onClick = {
                        val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
                        val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
                        Core.engine.sendClipboard(text.orEmpty(), peer.id)
                    }) { Text("Send clipboard") }
                }
                if (Core.trust.isTrusted(peer.id)) TextButton(onClick = { Core.trust.forget(peer.id); Core.changed() }) {
                    Text("Forget")
                }
            }
        }
    }
    Panel {
        OutlinedTextField(address, { address = it }, label = { Text("Connect by address (ip or ip:port)") },
            singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedButton(onClick = {
            val host = address.trim().substringBefore(':')
            if (host.isNotEmpty()) Core.connectManual(host,
                address.substringAfter(':', "").trim().toIntOrNull() ?: Protocol.API_PORT)
        }) { Text("Connect") }
    }
}

@Composable
private fun Transfers(tick: Int) {
    val context = LocalContext.current
    val active = if (tick >= 0) Core.engine.views() else emptyList()
    if (active.isEmpty()) Text("No transfers yet. Send something from the Devices tab or any app's Share menu.")
    active.forEach { TransferRow(it) }
    val history = Core.history.all()
    if (history.isNotEmpty()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("History", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = { context.startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)) }) {
                Text("Open folder")
            }
            TextButton(onClick = { Core.history.clear(); Core.changed() }) { Text("Clear") }
        }
        history.forEach { entry ->
            Panel {
                Text(entry.name)
                Text("${if (entry.incoming) "From" else "To"} ${entry.peer}, ${size(context, entry.size)}")
                if (entry.incoming) TextButton(onClick = {
                    try {
                        val uri = Uri.parse(entry.uri)
                        context.startActivity(Intent(Intent.ACTION_VIEW)
                            .setDataAndType(uri, context.contentResolver.getType(uri))
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    } catch (e: Exception) {
                        Core.toast("No app can open this file")
                    }
                }) { Text("Open file") }
            }
        }
    }
}

private fun size(context: Context, bytes: Long) = Formatter.formatFileSize(context, bytes)

@Composable
private fun TransferRow(t: TransferView) {
    val context = LocalContext.current
    Panel {
        Text(t.title, style = MaterialTheme.typography.titleMedium)
        Text("${if (t.outgoing) "To" else "From"} ${t.peer}: ${t.state}")
        val fraction = if (t.total > 0) t.done.toFloat() / t.total else 0f
        LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
        var detail = "${size(context, t.done)} of ${size(context, t.total)}"
        if (t.speed > 0) {
            val left = (t.total - t.done) / t.speed
            detail += ", %.1f MB/s, %d:%02d left".format(t.speed / 1_048_576.0, left / 60, left % 60)
        }
        Text(detail)
        t.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (t.state == "active") OutlinedButton(onClick = { Core.engine.pause(t.id) }) { Text("Pause") }
            if (t.state == "paused") Button(onClick = { Core.engine.resume(t.id) }) { Text("Resume") }
            val over = t.state == "done" || t.state == "failed" || t.state == "cancelled" || t.state == "rejected"
            TextButton(onClick = { Core.engine.cancel(t.id) }) { Text(if (over) "Remove" else "Cancel") }
        }
    }
}

@Composable
private fun Browser(tick: Int) {
    val context = LocalContext.current
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        if (it.isNotEmpty()) Core.portal.share(it)
    }
    Text("Let a device without Wi-Flyly send and receive files from its web browser.")
    val on = tick >= 0 && Core.portal.running
    Toggle("Web page", on) {
        if (it) {
            TransferService.start(context)
            Core.io.execute { Core.portal.start() }
        } else Core.io.execute { Core.portal.stop() }
    }
    if (!on) return
    Panel {
        val urls = Core.portal.urls()
        if (urls.isEmpty()) Text("No Wi-Fi or hotspot address found.")
        else {
            QrCode(urls.first())
            urls.forEach { Text(it.substringBefore("/#")) }
            Text("Code: ${Core.portal.pin}", style = MaterialTheme.typography.headlineSmall)
        }
        Text("Not encrypted. Use only on a network you trust. It turns off after 10 idle minutes.")
    }
    Panel {
        Text("${Core.portal.files.size} file(s) offered to the browser")
        Button(onClick = { pick.launch(arrayOf("*/*")) }) { Text("Choose files") }
        var text by remember { mutableStateOf(Core.portal.text) }
        OutlinedTextField(text, { text = it; Core.portal.text = it }, label = { Text("Text to share") },
            modifier = Modifier.fillMaxWidth())
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingsTab(tick: Int) {
    var name by remember { mutableStateOf(Core.settings.deviceName) }
    OutlinedTextField(name, { name = it; Core.settings.deviceName = it }, label = { Text("Device name") },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    Toggle("Save everything to one folder", tick >= 0 && Core.settings.flatMode) {
        Core.settings.flatMode = it
        Core.changed()
    }
    Text("Theme")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("system" to "System", "light" to "Light", "dark" to "Dark", "amoled" to "AMOLED").forEach { (key, label) ->
            FilterChip(selected = Core.settings.theme == key, label = { Text(label) },
                onClick = { Core.settings.theme = key; Core.changed() })
        }
    }
    Text("For long transfers with the screen off, set battery use for Wi-Flyly to Unrestricted in system settings.")
}

@Composable
fun ShareScreen(summary: String, onPick: (String) -> Unit, onClose: () -> Unit) {
    val tick = rememberTick()
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(summary, style = MaterialTheme.typography.headlineMedium)
        val list = peers(tick)
        if (list.isEmpty()) Text("Looking for devices…")
        list.forEach { peer ->
            if (Core.trust.isPaired(peer.id)) Button(onClick = { onPick(peer.id) }, modifier = Modifier.fillMaxWidth()) {
                Text("Send to ${peer.name}")
            } else OutlinedButton(onClick = { Core.pairing.pair(peer) }, modifier = Modifier.fillMaxWidth()) {
                Text("Pair with ${peer.name}")
            }
        }
        Spacer(Modifier.padding(4.dp))
        TextButton(onClick = onClose) { Text("Cancel") }
    }
    PromptDialog(tick)
}
