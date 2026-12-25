package com.wiflyly.transfer

import com.wiflyly.net.Protocol
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

object Checksums {
    fun newDigest(): MessageDigest = MessageDigest.getInstance("SHA-256")

    /** Feeds exactly [count] bytes of [input] into [digest]. */
    fun feed(digest: MessageDigest, input: InputStream, count: Long) {
        val buffer = ByteArray(Protocol.CHUNK)
        var left = count
        while (left > 0) {
            val read = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
            if (read < 0) throw IOException("File is shorter than expected")
            digest.update(buffer, 0, read)
            left -= read
        }
    }
}
