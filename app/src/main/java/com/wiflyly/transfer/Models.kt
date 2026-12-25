package com.wiflyly.transfer

import android.net.Uri
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/** Immutable snapshot for the UI. */
data class TransferView(val id: String, val outgoing: Boolean, val peer: String, val title: String,
                        val state: String, val done: Long, val total: Long, val speed: Long, val error: String?)

/** Moving average over about two seconds. */
class Meter {
    private val samples = ArrayDeque<Pair<Long, Long>>()

    @Synchronized
    fun add(bytes: Int) {
        samples.addLast(System.currentTimeMillis() to bytes.toLong())
        trim()
    }

    @Synchronized
    fun speed(): Long {
        trim()
        return samples.sumOf { it.second } / 2
    }

    private fun trim() {
        val limit = System.currentTimeMillis() - 2_000
        while (samples.isNotEmpty() && samples.first().first < limit) samples.removeFirst()
    }
}

/** States: pending, active, paused, done, failed, cancelled, rejected. */
abstract class Job(val id: String, val peerId: String, val peerName: String) {
    @Volatile var state = "pending"
    @Volatile var error: String? = null
    val meter = Meter()
    abstract val total: Long
    abstract val done: Long
    abstract val title: String
    val finished get() = state == "done" || state == "cancelled" || state == "failed" || state == "rejected"
}

class InFile(val id: String, val path: String, val size: Long) {
    @Volatile var uri: Uri? = null
    @Volatile var complete = false
    @Volatile var written = 0L
    var digest: MessageDigest? = null
    val writing = AtomicBoolean(false)
}

class Incoming(id: String, peerId: String, peerName: String, val files: List<InFile>) : Job(id, peerId, peerName) {
    override val total get() = files.sumOf { it.size }
    override val done get() = files.sumOf { if (it.complete) it.size else it.written }
    override val title get() = if (files.size == 1) files[0].path else "${files.size} files"
}

class OutFile(val id: String, val uri: Uri, val path: String, val size: Long, val modified: Long) {
    @Volatile var complete = false
    @Volatile var sent = 0L
    var hashFailures = 0
}

class Outgoing(id: String, peerId: String, peerName: String, val files: List<OutFile>) : Job(id, peerId, peerName) {
    @Volatile var socket: Socket? = null
    val running = AtomicBoolean(false)
    override val total get() = files.sumOf { it.size }
    override val done get() = files.sumOf { if (it.complete) it.size else it.sent }
    override val title get() = if (files.size == 1) files[0].path else "${files.size} files"
}
