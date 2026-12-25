package com.wiflyly.transfer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.util.Patterns
import com.wiflyly.Core
import com.wiflyly.Prompt
import com.wiflyly.data.Entry
import com.wiflyly.net.HttpClient
import com.wiflyly.net.Peer
import com.wiflyly.net.Protocol
import com.wiflyly.net.Reply
import com.wiflyly.net.Request
import com.wiflyly.storage.PathSanitizer
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

private class Paused : Exception()
private class Fatal(message: String) : Exception(message)

class TransferEngine {
    private val incoming = ConcurrentHashMap<String, Incoming>()
    private val outgoing = ConcurrentHashMap<String, Outgoing>()
    private val seenClips = LinkedHashMap<String, Long>()
    private val store = Core.app.getSharedPreferences("incoming", Context.MODE_PRIVATE)
    private val client get() = HttpClient(Core.identity)
    @Volatile private var lastNotify = 0L

    init {
        restore()
    }

    fun views(): List<TransferView> = (outgoing.values + incoming.values).map {
        TransferView(it.id, it is Outgoing, it.peerName, it.title, it.state, it.done, it.total,
            if (it.state == "active") it.meter.speed() else 0, it.error)
    }.sortedBy { it.state == "done" }

    fun activeCount() = (outgoing.values + incoming.values).count { it.state == "active" }

    private fun progress() {
        val now = System.currentTimeMillis()
        if (now - lastNotify > 250) {
            lastNotify = now
            Core.changed()
        }
    }

    // ---------- Sending ----------

    fun send(peerId: String, uris: List<Uri>) = start(peerId) { uris.mapIndexed { i, u -> Sources.describe(u, i) } }

    fun sendFolder(peerId: String, tree: Uri) = start(peerId) { Sources.tree(tree) }

    private fun start(peerId: String, files: () -> List<OutFile>) {
        Core.io.execute {
            try {
                val list = files()
                if (list.isEmpty()) return@execute Core.toast("Nothing to send")
                val name = Core.address(peerId)?.name ?: "Device"
                val job = Outgoing(UUID.randomUUID().toString(), peerId, name, list)
                outgoing[job.id] = job
                launch(job)
            } catch (e: Exception) {
                Core.toast("Could not read files: ${e.message}")
            }
        }
    }

    private fun launch(job: Outgoing) {
        Core.io.execute {
            // A previous attempt may still be unwinding after a pause.
            while (!job.running.compareAndSet(false, true)) Thread.sleep(100)
            try {
                run(job)
            } finally {
                job.running.set(false)
                Core.changed()
            }
        }
    }

    private fun run(job: Outgoing) {
        job.state = "active"
        job.error = null
        var failures = 0
        while (job.state == "active" || job.state == "pending") {
            val before = job.done
            try {
                sendAll(job)
                job.state = "done"
                job.files.forEach {
                    Core.history.add(Entry(it.path, job.peerName, false, System.currentTimeMillis(), it.size, it.uri.toString()))
                }
            } catch (e: Paused) {
                if (job.state != "cancelled") job.state = "paused"
            } catch (e: Fatal) {
                job.state = "failed"
                job.error = e.message
            } catch (e: Exception) {
                if (job.state == "paused" || job.state == "cancelled") return
                when (remoteState(job)) {
                    "paused" -> job.state = "paused"
                    "cancelled" -> job.state = "cancelled"
                    else -> {
                        failures = if (job.done > before) 1 else failures + 1
                        if (failures > 5) {
                            job.state = "paused"
                            job.error = "Connection lost: ${e.message}"
                        } else {
                            Thread.sleep(failures * 1000L)
                        }
                    }
                }
            }
            Core.changed()
        }
    }

    private fun peer(job: Job): Peer = Core.address(job.peerId) ?: throw IOException("Device is not on the network")

    private fun call(job: Job, method: String, path: String, json: JSONObject? = null) =
        peer(job).let { client.request(it.host, it.port, job.peerId, method, path, json) }

    private fun remoteState(job: Outgoing): String? = try {
        call(job, "GET", "/v1/transfers/${job.id}").json().optString("state")
    } catch (e: Exception) {
        null
    }

    private fun checkStopped(job: Outgoing) {
        if (job.state == "paused" || job.state == "cancelled") throw Paused()
    }

    private fun sendAll(job: Outgoing) {
        val list = JSONArray()
        job.files.forEach {
            list.put(JSONObject().put("fileId", it.id).put("path", it.path).put("size", it.size)
                .put("mime", Core.saver.mimeFor(it.path)).put("modified", it.modified))
        }
        val offer = call(job, "POST", "/v1/transfers", JSONObject().put("transferId", job.id).put("files", list))
        when (offer.status) {
            200, 202 -> Unit
            403 -> throw Fatal("Not paired with this device")
            507 -> throw Fatal("Not enough storage on the receiver")
            else -> throw Fatal("Offer refused (${offer.status})")
        }
        var status = offer.json()
        val deadline = System.currentTimeMillis() + 120_000
        while (status.optString("state") == "pending") {
            checkStopped(job)
            if (System.currentTimeMillis() > deadline) throw Fatal("The other device did not answer")
            job.state = "pending"
            Thread.sleep(1000)
            status = call(job, "GET", "/v1/transfers/${job.id}").json()
        }
        when (status.optString("state")) {
            "rejected" -> throw Fatal("Declined by the other device")
            "cancelled" -> throw Fatal("Cancelled by the other device")
            "paused" -> throw Paused()
        }
        checkStopped(job)
        job.state = "active"
        val offsets = HashMap<String, Long>()
        status.getJSONArray("files").let { a ->
            for (i in 0 until a.length()) offsets[a.getJSONObject(i).getString("fileId")] = a.getJSONObject(i).getLong("offset")
        }
        job.files.filterNot { it.complete }.forEach { sendFile(job, it, offsets[it.id] ?: 0L) }
    }

    private fun sendFile(job: Outgoing, file: OutFile, offset: Long) {
        checkStopped(job)
        require(offset in 0..file.size)
        val now = if (file.uri.scheme == "content") Sources.describe(file.uri, 0) else null
        if (now != null && (now.size != file.size || (file.modified > 0 && now.modified > 0 && now.modified != file.modified))) {
            throw Fatal("${file.path} changed during the transfer. Send it again.")
        }
        val digest = Checksums.newDigest()
        val target = peer(job)
        val input = Core.app.contentResolver.openInputStream(file.uri) ?: throw Fatal("Cannot read ${file.path}")
        input.use {
            file.sent = 0
            Checksums.feed(digest, input, offset)
            file.sent = offset
            client.open(target.host, target.port, job.peerId).use { socket ->
                job.socket = socket
                val out = BufferedOutputStream(socket.getOutputStream(), Protocol.CHUNK)
                client.writeHead(out, "PUT", "/v1/transfers/${job.id}/files/${file.id}?offset=$offset",
                    target.host, file.size - offset, "application/octet-stream")
                val buffer = ByteArray(Protocol.CHUNK)
                while (file.sent < file.size) {
                    checkStopped(job)
                    val n = input.read(buffer, 0, minOf(buffer.size.toLong(), file.size - file.sent).toInt())
                    if (n < 0) throw Fatal("${file.path} is shorter than expected")
                    out.write(buffer, 0, n)
                    digest.update(buffer, 0, n)
                    file.sent += n
                    job.meter.add(n)
                    progress()
                }
                out.flush()
                when (val code = client.read(socket).status) {
                    204 -> Unit
                    423 -> throw Paused()
                    else -> throw IOException("Upload failed ($code)")
                }
            }
        }
        val done = call(job, "POST", "/v1/transfers/${job.id}/files/${file.id}/complete",
            JSONObject().put("sha256", Protocol.hex(digest.digest())))
        if (done.status == 422) {
            if (++file.hashFailures > 1) throw Fatal("${file.path} failed verification twice")
            file.sent = 0
            throw IOException("Checksum mismatch, retrying")
        }
        if (done.status != 204) throw IOException("Could not finish (${done.status})")
        file.complete = true
        if (file.uri.scheme == "file") file.uri.path?.let { java.io.File(it).delete() }
    }

    // ---------- Controls ----------

    fun pause(id: String) {
        val job: Job = outgoing[id] ?: incoming[id] ?: return
        if (job.finished) return
        job.state = "paused"
        (job as? Outgoing)?.socket?.let { s -> Core.io.execute { runCatching { s.close() } } }
        if (job is Incoming) persist()
        remote(job, "POST", "/pause")
        Core.changed()
    }

    fun resume(id: String) {
        val job: Job = outgoing[id] ?: incoming[id] ?: return
        if (job.state != "paused") return
        job.error = null
        job.state = "active"
        if (job is Outgoing) {
            Core.io.execute {
                runCatching { call(job, "POST", "/v1/transfers/${job.id}/resume") }
                launch(job)
            }
        } else {
            remote(job, "POST", "/resume")
        }
        Core.changed()
    }

    fun cancel(id: String) {
        val job: Job = outgoing[id] ?: incoming[id] ?: return
        if (!job.finished) {
            remote(job, "DELETE", "")
            drop(job)
        } else {
            outgoing.remove(id)
            incoming.remove(id)
            persist()
        }
        Core.changed()
    }

    fun pauseAll() {
        (outgoing.values + incoming.values).filter { it.state == "active" }.forEach {
            it.state = "paused"
            (it as? Outgoing)?.socket?.let { s -> Core.io.execute { runCatching { s.close() } } }
        }
        persist()
    }

    private fun remote(job: Job, method: String, suffix: String) {
        Core.io.execute { runCatching { call(job, method, "/v1/transfers/${job.id}$suffix") } }
    }

    private fun drop(job: Job) {
        job.state = "cancelled"
        if (job is Outgoing) {
            job.socket?.let { s -> Core.io.execute { runCatching { s.close() } } }
        } else if (job is Incoming) {
            job.files.filterNot { it.complete }.forEach { f -> f.uri?.let { Core.saver.delete(it) } }
            persist()
        }
    }

    // ---------- Server side ----------

    fun offer(req: Request): Reply {
        val body = req.json()
        val tid = body.getString("transferId")
        require(tid.matches(Regex("[A-Za-z0-9-]{1,64}")))
        incoming[tid]?.let {
            return if (it.peerId == req.peerId) Reply.json(state(it), if (it.state == "pending") 202 else 200)
            else Reply.status(403)
        }
        val array = body.getJSONArray("files")
        require(array.length() in 1..5000)
        val files = (0 until array.length()).map {
            val o = array.getJSONObject(it)
            val file = InFile(o.getString("fileId"), o.getString("path"), o.getLong("size"))
            require(file.size >= 0 && file.id.matches(Regex("[A-Za-z0-9-]{1,64}")))
            PathSanitizer.segments(file.path)
            file
        }
        require(files.map { it.id }.toSet().size == files.size)
        if (files.sumOf { it.size } > StatFs(Environment.getExternalStorageDirectory().path).availableBytes) {
            return Reply.status(507)
        }
        val name = Core.trust.get(req.peerId)?.name ?: Core.discovery.peer(req.peerId)?.name ?: "Paired device"
        val job = Incoming(tid, req.peerId, name, files)
        incoming[tid] = job
        val trusted = Core.trust.isTrusted(req.peerId)
        if (trusted) {
            job.state = "active"
            persist()
        } else {
            Core.ask(Prompt("offer-$tid", name, null, "wants to send ${job.title}.") { accept, _ ->
                if (job.state == "pending") {
                    job.state = if (accept) "active" else "rejected"
                    persist()
                }
            })
        }
        Core.changed()
        return Reply.json(state(job), if (trusted) 200 else 202)
    }

    private fun offset(f: InFile): Long {
        if (f.complete) return f.size
        val length = f.uri?.let { Core.saver.length(it) } ?: 0L
        return Protocol.resumeOffset(length.coerceAtLeast(0), f.size)
    }

    private fun state(job: Incoming): JSONObject {
        val files = JSONArray()
        job.files.forEach { files.put(JSONObject().put("fileId", it.id).put("offset", offset(it))) }
        val name = if (job.state == "active") "accepted" else job.state
        return JSONObject().put("state", name).put("files", files)
    }

    /** Handles /v1/transfers/{tid}... for a device that owns the transfer. */
    fun handle(req: Request, parts: List<String>): Reply {
        val tid = parts[0]
        val job: Job = incoming[tid] ?: outgoing[tid] ?: return Reply.status(404)
        if (job.peerId != req.peerId) return Reply.status(403)
        val action = parts.getOrNull(1)
        return when {
            parts.size == 1 && req.method == "GET" ->
                Reply.json(if (job is Incoming) state(job) else JSONObject().put("state", job.state))
            parts.size == 1 && req.method == "DELETE" -> {
                if (!job.finished) drop(job)
                Core.changed()
                Reply.status(204)
            }
            action == "pause" && req.method == "POST" -> {
                if (!job.finished) {
                    job.state = "paused"
                    (job as? Outgoing)?.socket?.let { runCatching { it.close() } }
                    persist()
                    Core.changed()
                }
                Reply.status(204)
            }
            action == "resume" && req.method == "POST" -> {
                if (job.state == "paused") {
                    job.state = "active"
                    if (job is Outgoing) launch(job)
                    Core.changed()
                }
                Reply.status(204)
            }
            action == "files" && job is Incoming -> {
                val file = job.files.firstOrNull { it.id == parts.getOrNull(2) } ?: return Reply.status(404)
                when {
                    parts.size == 3 && req.method == "PUT" -> receive(req, job, file)
                    parts.size == 4 && parts[3] == "complete" && req.method == "POST" -> complete(req, job, file)
                    else -> Reply.status(404)
                }
            }
            else -> Reply.status(404)
        }
    }

    private fun receive(req: Request, job: Incoming, file: InFile): Reply {
        val from = req.query["offset"]?.toLongOrNull() ?: return Reply.status(400)
        if (file.complete) return Reply.status(if (from == file.size) 204 else 409)
        if (job.state == "paused") return Reply.status(423)
        if (job.state != "active") return Reply.status(403)
        if (!file.writing.compareAndSet(false, true)) return Reply.status(409)
        try {
            if (from != offset(file)) return Reply.status(409)
            if (req.body.remaining != file.size - from) return Reply.status(400)
            val uri = file.uri ?: Core.saver.create(file.path).also {
                file.uri = it
                persist()
            }
            file.written = from
            file.digest = FileReceiver.write(uri, from, file.size, req.body, { job.state != "active" }) {
                file.written += it
                job.meter.add(it)
                progress()
            }
            return when {
                job.state == "cancelled" -> {
                    Core.saver.delete(uri)
                    Reply.status(403)
                }
                job.state == "paused" -> Reply.status(423)
                file.digest == null -> Reply.status(400)
                else -> Reply.status(204)
            }
        } finally {
            file.writing.set(false)
        }
    }

    @Synchronized
    private fun complete(req: Request, job: Incoming, file: InFile): Reply {
        val expected = req.json(4096).getString("sha256")
        if (file.complete) return Reply.status(204)
        val uri = file.uri ?: return Reply.status(409)
        if (file.writing.get() || Core.saver.length(uri) != file.size) return Reply.status(409)
        val actual = file.digest?.let { Protocol.hex(it.digest()) } ?: FileReceiver.hash(uri, file.size)
        file.digest = null
        if (!actual.equals(expected, ignoreCase = true)) {
            Core.saver.delete(uri)
            file.uri = null
            file.written = 0
            persist()
            return Reply.status(422)
        }
        Core.saver.publish(uri)
        file.complete = true
        Core.history.add(Entry(file.path, job.peerName, true, System.currentTimeMillis(), file.size, uri.toString()))
        if (job.files.all { it.complete }) job.state = "done"
        persist()
        Core.changed()
        return Reply.status(204)
    }

    // ---------- Resume across restarts ----------

    @Synchronized
    private fun persist() {
        val editor = store.edit().clear()
        incoming.values.filter { !it.finished && it.state != "pending" }.forEach { job ->
            val files = JSONArray()
            job.files.forEach {
                files.put(JSONObject().put("id", it.id).put("path", it.path).put("size", it.size)
                    .put("uri", it.uri?.toString() ?: "").put("complete", it.complete))
            }
            editor.putString(job.id, JSONObject().put("peer", job.peerId).put("name", job.peerName).put("files", files).toString())
        }
        editor.apply()
    }

    private fun restore() {
        store.all.forEach { (tid, value) ->
            runCatching {
                val o = JSONObject(value as String)
                val array = o.getJSONArray("files")
                val files = (0 until array.length()).map { i ->
                    val f = array.getJSONObject(i)
                    InFile(f.getString("id"), f.getString("path"), f.getLong("size")).apply {
                        uri = f.optString("uri").takeIf { it.isNotEmpty() }?.let { Uri.parse(it) }
                        complete = f.optBoolean("complete")
                        written = if (complete) 0 else uri?.let { Core.saver.length(it).coerceAtLeast(0) } ?: 0
                    }
                }
                incoming[tid] = Incoming(tid, o.getString("peer"), o.getString("name"), files).apply { state = "paused" }
            }
        }
    }

    // ---------- Clipboard ----------

    @Synchronized
    private fun duplicate(id: String, text: String): Boolean {
        val now = System.currentTimeMillis()
        val hash = "h:" + Protocol.hex(Protocol.sha256(text.toByteArray()))
        val repeated = seenClips.containsKey(id) || now - (seenClips[hash] ?: 0L) < 5_000
        seenClips[id] = now
        seenClips[hash] = now
        while (seenClips.size > 100) seenClips.remove(seenClips.keys.first())
        return repeated
    }

    fun receiveClipboard(req: Request): Reply {
        if (req.body.remaining > Protocol.MAX_CLIPBOARD * 6L) return Reply.status(413)
        val o = req.json()
        val text = o.getString("text")
        if (text.toByteArray().size > Protocol.MAX_CLIPBOARD) return Reply.status(413)
        if (!duplicate(o.getString("id"), text)) setClipboard(text)
        return Reply.status(204)
    }

    fun setClipboard(text: String) {
        Core.main.post {
            val manager = Core.app.getSystemService(ClipboardManager::class.java)
            manager.setPrimaryClip(ClipData.newPlainText("Wi-Flyly", text))
            Core.toast("Clipboard received")
        }
    }

    /** Sends text to [peerId], or to every paired device currently visible. */
    fun sendClipboard(text: String, peerId: String? = null) {
        if (text.isEmpty()) return Core.toast("Clipboard is empty")
        if (text.toByteArray().size > Protocol.MAX_CLIPBOARD) return Core.toast("Text is over 256 KiB")
        Core.io.execute {
            var targets = emptyList<Peer>()
            // Discovery may have only just started, for example from the Quick Settings tile.
            for (attempt in 1..10) {
                targets = if (peerId != null) listOfNotNull(Core.address(peerId))
                else (Core.discovery.peers().map { it.id } + Core.trust.all().map { it.id }).distinct()
                    .filter { Core.trust.isPaired(it) }.mapNotNull { Core.address(it) }
                if (targets.isNotEmpty()) break
                Thread.sleep(200)
            }
            val kind = if (Patterns.WEB_URL.matcher(text.trim()).matches()) "url" else "text"
            val body = JSONObject().put("id", UUID.randomUUID().toString()).put("kind", kind)
                .put("text", text).put("createdAt", System.currentTimeMillis())
            val sent = targets.count {
                runCatching { client.request(it.host, it.port, it.id, "POST", "/v1/clipboard", body).status == 204 }
                    .getOrDefault(false)
            }
            Core.toast(if (sent > 0) "Clipboard sent" else "No paired device reachable")
        }
    }
}
