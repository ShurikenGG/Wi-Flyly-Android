package com.wiflyly.net

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URLDecoder

object Http {
    fun readLine(input: InputStream, max: Int = 8192): String {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) throw EOFException("Connection closed")
            if (b == '\n'.code) break
            if (b != '\r'.code) out.write(b)
            if (out.size() > max) throw IOException("Header too long")
        }
        return out.toString("UTF-8")
    }

    fun readHeaders(input: InputStream): Map<String, String> {
        val headers = HashMap<String, String>()
        repeat(64) {
            val line = readLine(input)
            if (line.isEmpty()) return headers
            val colon = line.indexOf(':')
            if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
        }
        throw IOException("Too many headers")
    }

    fun writeHead(out: OutputStream, first: String, headers: Map<String, String>) {
        val text = StringBuilder(first).append("\r\n")
        headers.forEach { (k, v) -> text.append(k).append(": ").append(v).append("\r\n") }
        out.write(text.append("\r\n").toString().toByteArray(Charsets.ISO_8859_1))
    }

    fun query(raw: String): Map<String, String> = raw.split('&').filter { it.contains('=') }.associate {
        URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
    }
}

/** A body limited to Content-Length, so a handler can never read past its request. */
class BoundedInput(private val source: InputStream, var remaining: Long) : InputStream() {
    override fun read(): Int {
        if (remaining <= 0) return -1
        val b = source.read()
        if (b >= 0) remaining--
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (remaining <= 0) return -1
        val n = source.read(b, off, minOf(len.toLong(), remaining).toInt())
        if (n > 0) remaining -= n
        return n
    }
}
