package com.wiflyly.transfer

import android.net.Uri
import com.wiflyly.Core
import com.wiflyly.net.Protocol
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.MessageDigest

object FileReceiver {
    /**
     * Appends [body] to a pending item from [offset]. Returns the digest of the whole file once
     * [size] bytes are present, or null if the stream ended early or [stop] turned true.
     */
    fun write(uri: Uri, offset: Long, size: Long, body: InputStream,
              stop: () -> Boolean, progress: (Int) -> Unit): MessageDigest? {
        val digest = Checksums.newDigest()
        if (offset > 0) {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(Core.saver.open(uri, "r")).use {
                Checksums.feed(digest, it, offset)
            }
        }
        var position = offset
        Core.saver.open(uri, "rw").use { descriptor ->
            FileOutputStream(descriptor.fileDescriptor).channel.use { channel ->
                channel.truncate(offset)
                channel.position(offset)
                val buffer = ByteArray(Protocol.CHUNK)
                while (position < size && !stop()) {
                    val read = body.read(buffer, 0, minOf(buffer.size.toLong(), size - position).toInt())
                    if (read < 0) break
                    val chunk = ByteBuffer.wrap(buffer, 0, read)
                    while (chunk.hasRemaining()) channel.write(chunk)
                    digest.update(buffer, 0, read)
                    position += read
                    progress(read)
                }
            }
        }
        return if (position == size) digest else null
    }

    fun hash(uri: Uri, size: Long): String {
        val digest = Checksums.newDigest()
        android.os.ParcelFileDescriptor.AutoCloseInputStream(Core.saver.open(uri, "r")).use {
            Checksums.feed(digest, it, size)
        }
        return Protocol.hex(digest.digest())
    }
}
