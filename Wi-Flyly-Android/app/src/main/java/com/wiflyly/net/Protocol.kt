package com.wiflyly.net

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** Wire constants and pure functions shared with Wi-Flyly-Windows (protocol v1). */
object Protocol {
    const val VERSION = 1
    const val DISCOVERY_PORT = 47819
    const val API_PORT = 47820
    const val MULTICAST = "239.255.77.77"
    const val MAX_DATAGRAM = 1200
    const val QUERY = 1
    const val ANNOUNCE = 2
    const val REPLY = 3
    const val BYE = 4
    const val CHUNK = 256 * 1024
    const val RESUME_ALIGN = 1024L * 1024L
    const val MAX_CLIPBOARD = 256 * 1024
    private val MAGIC = byteArrayOf('W'.code.toByte(), 'F'.code.toByte(), 'L'.code.toByte(), 'Y'.code.toByte())

    fun sha256(vararg parts: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        parts.forEach { digest.update(it) }
        return digest.digest()
    }

    fun b64(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    fun unb64(text: String): ByteArray = Base64.getUrlDecoder().decode(text)
    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    fun random(size: Int): ByteArray = ByteArray(size).also { SecureRandom().nextBytes(it) }

    /** fpA and fpB are the raw 32-byte SHA-256 digests of each public key, not their text form. */
    fun commitment(fpA: ByteArray, nA: ByteArray): ByteArray =
        sha256("wf-commit".toByteArray(Charsets.US_ASCII), fpA, nA)

    fun sasCode(fpA: ByteArray, fpB: ByteArray, nA: ByteArray, nB: ByteArray): String {
        val hash = sha256("wf-sas".toByteArray(Charsets.US_ASCII), fpA, fpB, nA, nB)
        val number = ByteBuffer.wrap(hash, 0, 4).int.toLong() and 0xffffffffL
        return (number % 10000).toString().padStart(4, '0')
    }

    fun encodePacket(type: Int, json: String): ByteArray {
        val payload = json.toByteArray(Charsets.UTF_8)
        require(payload.size + 8 <= MAX_DATAGRAM) { "Discovery payload too large" }
        return ByteBuffer.allocate(8 + payload.size)
            .put(MAGIC).put(VERSION.toByte()).put(type.toByte())
            .putShort(payload.size.toShort()).put(payload).array()
    }

    /** Returns (type, json), or null for anything that is not a valid v1 packet. */
    fun decodePacket(data: ByteArray, length: Int): Pair<Int, String>? {
        if (length < 8 || length > MAX_DATAGRAM) return null
        if (!data.copyOfRange(0, 4).contentEquals(MAGIC) || data[4].toInt() != VERSION) return null
        val type = data[5].toInt()
        val size = ByteBuffer.wrap(data, 6, 2).short.toInt() and 0xffff
        if (type !in QUERY..BYE || size != length - 8) return null
        return type to String(data, 8, size, Charsets.UTF_8)
    }

    fun resumeOffset(written: Long, size: Long): Long =
        if (written >= size) size else written - written % RESUME_ALIGN
}
