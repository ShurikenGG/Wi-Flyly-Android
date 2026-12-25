package com.wiflyly.net

import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import javax.net.ssl.SSLSocket

class Response(val status: Int, val body: String) {
    fun json() = JSONObject(body)
}

/** HTTP/1.1 over mutual TLS. The server key must match [expectedId] when one is given. */
class HttpClient(private val identity: Identity) {
    fun open(host: String, port: Int, expectedId: String?, timeout: Int = 30_000): SSLSocket {
        val socket = identity.tls.socketFactory.createSocket() as SSLSocket
        try {
            socket.connect(InetSocketAddress(host, port), 5_000)
            socket.soTimeout = timeout
            socket.enabledProtocols = arrayOf("TLSv1.3")
            socket.startHandshake()
            val actual = identity.peerId(socket.session)
            if (expectedId != null && actual != expectedId) throw IOException("Device identity changed. Pair again.")
            return socket
        } catch (e: Exception) {
            socket.close()
            throw e
        }
    }

    fun request(host: String, port: Int, id: String?, method: String, path: String,
                json: JSONObject? = null, timeout: Int = 30_000): Response =
        open(host, port, id, timeout).use { socket ->
            val data = json?.toString()?.toByteArray() ?: ByteArray(0)
            val out = BufferedOutputStream(socket.getOutputStream())
            writeHead(out, method, path, host, data.size.toLong(), "application/json")
            out.write(data)
            out.flush()
            read(socket)
        }

    fun writeHead(out: OutputStream, method: String, path: String, host: String, length: Long, type: String) {
        Http.writeHead(out, "$method $path HTTP/1.1", linkedMapOf(
            "Host" to host, "Content-Type" to type, "Content-Length" to length.toString(), "Connection" to "close"))
    }

    fun read(socket: SSLSocket): Response {
        val input = BufferedInputStream(socket.getInputStream())
        val status = Http.readLine(input).split(' ').getOrNull(1)?.toIntOrNull() ?: throw IOException("Bad response")
        val length = Http.readHeaders(input)["content-length"]?.toLongOrNull() ?: 0L
        if (length > 2 * 1024 * 1024) throw IOException("Response too large")
        return Response(status, String(BoundedInput(input, length).readBytes(), Charsets.UTF_8))
    }
}
