package com.wiflyly.net

import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.StatFs
import com.wiflyly.Core
import com.wiflyly.data.Entry
import com.wiflyly.storage.PathSanitizer
import com.wiflyly.transfer.FileReceiver
import com.wiflyly.transfer.OutFile
import com.wiflyly.transfer.Sources
import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** Plain HTTP portal for devices without the app. Off by default. */
class WebPortal {
    private class Upload(val name: String, val size: Long) {
        var uri: Uri? = null
        var digest: MessageDigest? = null
        var done = false
    }

    private var server: HttpServer? = null
    private var timer: ScheduledExecutorService? = null
    private val sessions = ConcurrentHashMap.newKeySet<String>()
    private val uploads = ConcurrentHashMap<String, Upload>()
    private var failures = 0
    private var lockedUntil = 0L
    @Volatile private var active = 0
    @Volatile private var lastUsed = 0L
    @Volatile var files: List<OutFile> = emptyList()
    @Volatile var text = ""
    @Volatile var pin = ""
        private set
    @Volatile var token = ""
        private set

    val running get() = server != null

    fun addresses(): List<String> = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        .filter { it.isUp && !it.isLoopback && !it.name.startsWith("rmnet") && !it.name.startsWith("tun") }
        .flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>()
        .filter { it.isSiteLocalAddress }.mapNotNull { it.hostAddress }

    fun urls(): List<String> = server?.let { s -> addresses().map { "http://$it:${s.port}/#$token" } }.orEmpty()

    fun share(uris: List<Uri>) {
        Core.io.execute {
            runCatching { files = uris.mapIndexed { i, u -> Sources.describe(u, i) } }
                .onFailure { Core.toast("Could not read files") }
            Core.changed()
        }
    }

    @Synchronized
    fun start() {
        if (server != null) return
        val socket = (8080..8089).firstNotNullOfOrNull { port ->
            val s = ServerSocket()
            try {
                s.reuseAddress = true
                s.bind(InetSocketAddress(port))
                s
            } catch (e: Exception) {
                s.close()
                null
            }
        } ?: return Core.toast("Ports 8080 to 8089 are all busy")
        val random = SecureRandom()
        token = Protocol.hex(Protocol.random(16))
        pin = random.nextInt(1_000_000).toString().padStart(6, '0')
        failures = 0
        sessions.clear()
        lastUsed = System.currentTimeMillis()
        server = HttpServer(socket, { "" }, ::handle).also { it.start() }
        timer = Executors.newSingleThreadScheduledExecutor().also {
            it.scheduleWithFixedDelay({
                if (active == 0 && System.currentTimeMillis() - lastUsed > 10 * 60_000) stop()
            }, 30, 30, TimeUnit.SECONDS)
        }
        Core.changed()
    }

    @Synchronized
    fun stop() {
        server?.stop() ?: return
        server = null
        timer?.shutdown()
        sessions.clear()
        uploads.values.filterNot { it.done }.forEach { u -> u.uri?.let { Core.saver.delete(it) } }
        uploads.clear()
        Core.changed()
    }

    private fun handle(req: Request): Reply {
        // Only accept requests addressed to our own IP, which blocks DNS rebinding.
        val port = server?.port ?: return Reply.status(503)
        if (req.headers["host"] !in addresses().map { "$it:$port" }) return Reply.status(403)
        if (req.method == "GET" && req.path == "/") {
            val page = Core.app.assets.open("web/index.html").use { it.readBytes() }
            return Reply.bytes(page, "text/html; charset=utf-8")
        }
        if (req.method != "GET" && req.headers["x-wiflyly"] != "1") return Reply.status(403)
        if (req.method == "POST" && req.path == "/web/session") return login(req)
        val cookie = req.headers["cookie"]?.split(';')?.map { it.trim() }
            ?.firstOrNull { it.startsWith("wf=") }?.removePrefix("wf=")
        if (cookie == null || cookie !in sessions) return Reply.status(401)
        lastUsed = System.currentTimeMillis()
        val parts = req.path.removePrefix("/web/").split('/')
        return when {
            req.method == "GET" && req.path == "/web/files" -> {
                val list = JSONArray()
                files.forEach { list.put(JSONObject().put("id", it.id).put("name", it.path).put("size", it.size)) }
                Reply.json(JSONObject().put("files", list))
            }
            req.method == "GET" && parts.size == 2 && parts[0] == "files" -> download(req, parts[1])
            req.method == "GET" && req.path == "/web/clipboard" -> Reply.json(JSONObject().put("text", text))
            req.method == "POST" && req.path == "/web/clipboard" -> {
                val value = req.json(Protocol.MAX_CLIPBOARD * 6).getString("text")
                if (value.toByteArray().size > Protocol.MAX_CLIPBOARD) return Reply.status(413)
                Core.engine.setClipboard(value)
                Reply.status(204)
            }
            req.method == "POST" && req.path == "/web/uploads" -> offer(req)
            req.method == "PUT" && parts.size == 2 && parts[0] == "uploads" -> receive(req, parts[1])
            req.method == "POST" && parts.size == 3 && parts[0] == "uploads" && parts[2] == "complete" ->
                complete(req, parts[1])
            else -> Reply.status(404)
        }
    }

    @Synchronized
    private fun login(req: Request): Reply {
        if (System.currentTimeMillis() < lockedUntil) return Reply.status(429)
        val body = req.json(1024)
        val ok = MessageDigest.isEqual(body.optString("token").toByteArray(), token.toByteArray()) ||
            MessageDigest.isEqual(body.optString("pin").toByteArray(), pin.toByteArray())
        if (!ok) {
            if (++failures >= 5) {
                failures = 0
                lockedUntil = System.currentTimeMillis() + 60_000
            }
            return Reply.status(401)
        }
        val id = Protocol.hex(Protocol.random(16))
        sessions.add(id)
        return Reply(204, headers = mapOf("Set-Cookie" to "wf=$id; HttpOnly; SameSite=Strict; Path=/"))
    }

    private fun download(req: Request, id: String): Reply {
        val file = files.firstOrNull { it.id == id } ?: return Reply.status(404)
        var from = 0L
        var to = file.size - 1
        val range = Regex("bytes=(\\d*)-(\\d*)").matchEntire(req.headers["range"] ?: "")
        if (range != null) {
            val (a, b) = range.destructured
            if (a.isNotEmpty()) {
                from = a.toLong()
                if (b.isNotEmpty()) to = minOf(to, b.toLong())
            } else if (b.isNotEmpty()) {
                from = maxOf(0, file.size - b.toLong())
            }
            if (from > to) return Reply(416, headers = mapOf("Content-Range" to "bytes */${file.size}"))
        }
        val input = if (file.uri.scheme == "file") java.io.FileInputStream(file.uri.path!!)
        else ParcelFileDescriptor.AutoCloseInputStream(Core.saver.open(file.uri, "r"))
        var skipped = 0L
        while (skipped < from) {
            val n = input.skip(from - skipped)
            if (n <= 0) break
            skipped += n
        }
        val encoded = Uri.encode(file.path.substringAfterLast('/'))
        val headers = mutableMapOf("Content-Disposition" to "attachment; filename*=UTF-8''$encoded", "Accept-Ranges" to "bytes")
        if (range != null) headers["Content-Range"] = "bytes $from-$to/${file.size}"
        return Reply(if (range != null) 206 else 200, "application/octet-stream", maxOf(0, to - from + 1), input, headers)
    }

    private fun offer(req: Request): Reply {
        val body = req.json(8192)
        val name = body.getString("name")
        val size = body.getLong("size")
        require(size >= 0)
        PathSanitizer.segments(name)
        if (size > StatFs(Environment.getExternalStorageDirectory().path).availableBytes) return Reply.status(507)
        if (uploads.size > 500) return Reply.status(429)
        val id = UUID.randomUUID().toString()
        uploads[id] = Upload(name.substringAfterLast('/'), size)
        return Reply.json(JSONObject().put("id", id).put("offset", 0))
    }

    private fun receive(req: Request, id: String): Reply {
        val upload = uploads[id] ?: return Reply.status(404)
        synchronized(upload) {
            val from = req.query["offset"]?.toLongOrNull() ?: return Reply.status(400)
            val have = upload.uri?.let { Core.saver.length(it) } ?: 0L
            if (upload.done || from !in 0..have || req.body.remaining != upload.size - from) return Reply.status(409)
            val uri = upload.uri ?: Core.saver.create(upload.name).also { upload.uri = it }
            active++
            try {
                upload.digest = FileReceiver.write(uri, from, upload.size, req.body, { !running }) {
                    lastUsed = System.currentTimeMillis()
                }
            } finally {
                active--
            }
            return Reply.status(if (upload.digest != null) 204 else 400)
        }
    }

    private fun complete(req: Request, id: String): Reply {
        val upload = uploads[id] ?: return Reply.status(404)
        val expected = req.json(1024).optString("sha256")
        synchronized(upload) {
            if (upload.done) return Reply.status(204)
            val uri = upload.uri ?: return Reply.status(409)
            val digest = upload.digest ?: return Reply.status(409)
            val actual = Protocol.hex(digest.digest())
            upload.digest = null
            if (expected.isNotEmpty() && !actual.equals(expected, true)) {
                Core.saver.delete(uri)
                upload.uri = null
                return Reply.status(422)
            }
            Core.saver.publish(uri)
            upload.done = true
            Core.history.add(Entry(upload.name, "Browser", true, System.currentTimeMillis(), upload.size, uri.toString()))
        }
        Core.changed()
        return Reply.status(204)
    }
}
