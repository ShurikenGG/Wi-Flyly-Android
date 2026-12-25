package com.wiflyly.net

import org.json.JSONObject
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

data class Peer(val id: String, val name: String, val os: String, val host: String, val port: Int,
                val lastSeen: Long, val manual: Boolean = false)

class Discovery(private val selfId: String, private val name: () -> String, private val onChange: () -> Unit,
                private val onSeen: (Peer) -> Unit) {
    private val found = ConcurrentHashMap<String, Peer>()
    private var socket: MulticastSocket? = null
    private var timer: ScheduledExecutorService? = null
    private val joined = HashSet<String>()
    private val group = InetAddress.getByName(Protocol.MULTICAST)

    fun peers(): List<Peer> = found.values.sortedBy { it.name.lowercase() }
    fun peer(id: String) = found[id]

    fun addManual(peer: Peer) {
        found[peer.id] = peer.copy(manual = true)
        onChange()
    }

    @Synchronized
    fun start() {
        if (socket != null) return
        val s = MulticastSocket(null as java.net.SocketAddress?)
        s.reuseAddress = true
        s.bind(InetSocketAddress(Protocol.DISCOVERY_PORT))
        s.broadcast = true
        socket = s
        Thread({ receive(s) }, "discovery").start()
        val t = Executors.newSingleThreadScheduledExecutor()
        timer = t
        listOf(0L, 200L, 600L).forEach { delay ->
            t.schedule({ safe { join(s); broadcast(s, Protocol.QUERY) } }, delay, TimeUnit.MILLISECONDS)
        }
        t.scheduleWithFixedDelay({ safe { join(s); broadcast(s, Protocol.ANNOUNCE); expire() } }, 1, 5, TimeUnit.SECONDS)
    }

    @Synchronized
    fun stop() {
        val s = socket ?: return
        socket = null
        val t = timer
        timer = null
        // Sending must happen off the main thread.
        t?.execute { safe { broadcast(s, Protocol.BYE) }; s.close() }
        t?.shutdown()
        joined.clear()
        found.clear()
        onChange()
    }

    private fun safe(block: () -> Unit) {
        try { block() } catch (e: Exception) { /* interface went away or permission missing */ }
    }

    private fun interfaces(): List<NetworkInterface> =
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().filter { ni ->
            ni.isUp && !ni.isLoopback && ni.interfaceAddresses.any { it.address is Inet4Address }
        }

    private fun join(s: MulticastSocket) {
        interfaces().filter { it.supportsMulticast() }.forEach { ni ->
            val key = ni.name + ni.interfaceAddresses.joinToString { it.address.hostAddress ?: "" }
            if (joined.add(key)) safe { s.joinGroup(InetSocketAddress(group, Protocol.DISCOVERY_PORT), ni) }
        }
    }

    private fun packet(type: Int): ByteArray = Protocol.encodePacket(type, JSONObject()
        .put("id", selfId).put("name", name().take(40)).put("os", "android").put("port", Protocol.API_PORT).toString())

    private fun broadcast(s: MulticastSocket, type: Int) {
        val data = packet(type)
        interfaces().forEach { ni ->
            ni.interfaceAddresses.mapNotNull { it.broadcast }.forEach { address ->
                safe { s.send(DatagramPacket(data, data.size, address, Protocol.DISCOVERY_PORT)) }
            }
            if (ni.supportsMulticast()) safe {
                s.networkInterface = ni
                s.send(DatagramPacket(data, data.size, group, Protocol.DISCOVERY_PORT))
            }
        }
    }

    private fun receive(s: MulticastSocket) {
        val buffer = ByteArray(Protocol.MAX_DATAGRAM + 1)
        while (!s.isClosed) {
            try {
                val p = DatagramPacket(buffer, buffer.size)
                s.receive(p)
                val (type, text) = Protocol.decodePacket(buffer, p.length) ?: continue
                val json = JSONObject(text)
                val id = json.getString("id")
                if (id == selfId || id.length != 43) continue
                if (type == Protocol.BYE) {
                    if (found[id]?.host == p.address.hostAddress) { found.remove(id); onChange() }
                    continue
                }
                if (found.size >= 64 && !found.containsKey(id)) continue
                val peer = Peer(id, json.optString("name", "Device").take(40), json.optString("os"),
                    p.address.hostAddress ?: continue, json.optInt("port", Protocol.API_PORT), System.currentTimeMillis())
                val old = found.put(id, peer)
                onSeen(peer)
                if (old == null || old.host != peer.host || old.name != peer.name) onChange()
                if (type == Protocol.QUERY) {
                    val reply = packet(Protocol.REPLY)
                    s.send(DatagramPacket(reply, reply.size, p.address, p.port))
                }
            } catch (e: Exception) {
                if (s.isClosed) return
            }
        }
    }

    private fun expire() {
        val limit = System.currentTimeMillis() - 15_000
        if (found.values.removeAll { !it.manual && it.lastSeen < limit }) onChange()
    }
}
