package com.wiflyly.net

import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.InputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocket

class Request(
    val method: String,
    val path: String,
    val query: Map<String, String>,
    val headers: Map<String, String>,
    val body: BoundedInput,
    val ip: String,
    val peerId: String
) {
    fun json(max: Int = 2 * 1024 * 1024): JSONObject {
        require(body.remaining <= max) { "Body too large" }
        return JSONObject(String(body.readBytes(), Charsets.UTF_8))
    }
}

class Reply(
    val status: Int,
    val type: String = "application/json",
    val length: Long = 0,
    val stream: InputStream? = null,
    val headers: Map<String, String> = emptyMap()
) {
    companion object {
        fun status(code: Int) = Reply(code)
        fun json(o: JSONObject, code: Int = 200, headers: Map<String, String> = emptyMap()): Reply =
            bytes(o.toString().toByteArray(), "application/json", code, headers)
        fun bytes(data: ByteArray, type: String, code: Int = 200, headers: Map<String, String> = emptyMap()) =
            Reply(code, type, data.size.toLong(), data.inputStream(), headers)
    }
}

/** Small HTTP/1.1 server: one request per connection, Content-Length bodies only. */
class HttpServer(
    private val socket: ServerSocket,
    private val peerId: (Socket) -> String,
    private val handle: (Request) -> Reply
) {
    private val pool = ThreadPoolExecutor(0, 24, 30, TimeUnit.SECONDS, SynchronousQueue<Runnable>())
    val port: Int get() = socket.localPort

    fun start() {
        Thread({
            while (!socket.isClosed) {
                val client = try { socket.accept() } catch (e: Exception) { continue }
                try { pool.execute { serve(client) } } catch (e: Exception) { client.close() }
            }
        }, "http-$port").start()
    }

    private fun serve(client: Socket) {
        client.use { s ->
            try {
                s.soTimeout = 30_000
                if (s is SSLSocket) s.startHandshake()
                val input = BufferedInputStream(s.getInputStream(), Protocol.CHUNK)
                val out = BufferedOutputStream(s.getOutputStream(), Protocol.CHUNK)
                val parts = Http.readLine(input).split(' ')
                if (parts.size != 3) return
                val headers = Http.readHeaders(input)
                if (headers.containsKey("transfer-encoding")) return send(out, Reply.status(411))
                val length = headers["content-length"]?.toLongOrNull() ?: 0L
                if (length < 0) return send(out, Reply.status(400))
                val target = parts[1]
                val body = BoundedInput(input, length)
                val reply = try {
                    handle(Request(parts[0], target.substringBefore('?'), Http.query(target.substringAfter('?', "")),
                        headers, body, s.inetAddress.hostAddress ?: "", peerId(s)))
                } catch (e: IllegalArgumentException) {
                    Reply.status(400)
                } catch (e: org.json.JSONException) {
                    Reply.status(400)
                }
                send(out, reply)
                // Drain small leftovers so the client can read the reply instead of seeing a reset.
                if (body.remaining in 1..(4L * 1024 * 1024)) body.skip(body.remaining)
            } catch (e: Exception) {
                // A dropped connection is normal during pause, cancel or Wi-Fi changes.
            }
        }
    }

    private fun send(out: BufferedOutputStream, reply: Reply) {
        val headers = linkedMapOf("Content-Type" to reply.type, "Content-Length" to reply.length.toString(),
            "Connection" to "close", "Cache-Control" to "no-store")
        headers.putAll(reply.headers)
        Http.writeHead(out, "HTTP/1.1 ${reply.status} OK", headers)
        reply.stream?.use { input ->
            val buffer = ByteArray(Protocol.CHUNK)
            var left = reply.length
            while (left > 0) {
                val n = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                if (n < 0) break
                out.write(buffer, 0, n)
                left -= n
            }
        }
        out.flush()
    }

    fun stop() {
        runCatching { socket.close() }
        pool.shutdown()
    }
}
