package com.wiflyly

import com.wiflyly.net.Protocol
import com.wiflyly.storage.PathSanitizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ProtocolTest {
    private val fpA = ByteArray(32) { 1 }
    private val fpB = ByteArray(32) { 2 }
    private val nA = ByteArray(32) { 3 }
    private val nB = ByteArray(32) { 4 }

    /** Wi-Flyly-Windows must produce the same values. */
    @Test fun interopVectors() {
        assertEquals("R9ld5PvLcO91XWou3ue5jhfqjqOlgDJk7uHPlIZD9IY", Protocol.b64(Protocol.commitment(fpA, nA)))
        assertEquals("4807", Protocol.sasCode(fpA, fpB, nA, nB))
    }

    @Test fun packets() {
        val data = Protocol.encodePacket(Protocol.QUERY, "{}")
        assertEquals("57464c59010100027b7d", Protocol.hex(data))
        assertEquals(Protocol.QUERY to "{}", Protocol.decodePacket(data, data.size))
        assertNull(Protocol.decodePacket(data, data.size - 1))
    }

    @Test fun resumeOffsets() {
        assertEquals(1_048_576L, Protocol.resumeOffset(1_500_000, 3_000_000))
        assertEquals(3_000_000L, Protocol.resumeOffset(3_000_000, 3_000_000))
    }

    @Test fun paths() {
        assertEquals(listOf("Trip", "a_b.jpg"), PathSanitizer.segments("Trip\\a?b.jpg"))
        assertEquals(listOf("_CON.txt"), PathSanitizer.segments("CON.txt"))
        assertThrows(IllegalArgumentException::class.java) { PathSanitizer.segments("a/../b") }
        assertThrows(IllegalArgumentException::class.java) { PathSanitizer.segments("/etc/hosts") }
        assertEquals("a (2).txt", PathSanitizer.unique("a.txt") { it == "a.txt" || it == "a (1).txt" })
    }
}
