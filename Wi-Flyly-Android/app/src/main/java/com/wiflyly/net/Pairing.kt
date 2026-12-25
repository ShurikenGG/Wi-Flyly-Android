package com.wiflyly.net

import com.wiflyly.Core
import com.wiflyly.Prompt
import com.wiflyly.data.Trusted
import org.json.JSONObject
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Short authentication string pairing: both screens show the same 4 digits. */
class Pairing {
    private class Session(val peerId: String, val name: String, val os: String, val commit: ByteArray,
                          val ip: String) {
        val nB = Protocol.random(32)
        val created = System.currentTimeMillis()
        var revealed = false
        @Volatile var accepted = false
        @Volatile var remember = false
        val answered = CountDownLatch(1)
        fun expired() = System.currentTimeMillis() - created > 60_000
    }

    private val sessions = ConcurrentHashMap<String, Session>()
    private val attempts = HashMap<String, MutableList<Long>>()

    @Synchronized
    private fun allow(ip: String): Boolean {
        val now = System.currentTimeMillis()
        attempts.values.forEach { list -> list.removeAll { now - it > 60_000 } }
        attempts.values.removeAll { it.isEmpty() }
        val list = attempts.getOrPut(ip) { mutableListOf() }
        if (list.size >= 3) return false
        list.add(now)
        return true
    }

    fun start(req: Request): Reply {
        if (!allow(req.ip)) return Reply.status(429)
        sessions.values.removeAll { it.expired() }
        val body = req.json(4096)
        val commit = Protocol.unb64(body.getString("commit"))
        require(commit.size == 32)
        val id = UUID.randomUUID().toString()
        val session = Session(req.peerId, body.optString("name", "Device").take(40), body.optString("os").take(16), commit, req.ip)
        sessions[id] = session
        return Reply.json(JSONObject().put("pairId", id).put("nB", Protocol.b64(session.nB)))
    }

    private fun session(req: Request, body: JSONObject): Pair<String, Session>? {
        val id = body.getString("pairId")
        val s = sessions[id] ?: return null
        return if (s.peerId == req.peerId && !s.expired()) id to s else null
    }

    fun reveal(req: Request): Reply {
        val body = req.json(4096)
        val (pairId, s) = session(req, body) ?: return Reply.status(403)
        val nA = Protocol.unb64(body.getString("nA"))
        val fpA = Protocol.unb64(s.peerId)
        synchronized(s) {
            if (s.revealed || nA.size != 32 || !Protocol.commitment(fpA, nA).contentEquals(s.commit)) {
                sessions.remove(pairId)
                return Reply.status(403)
            }
            s.revealed = true
        }
        val code = Protocol.sasCode(fpA, Core.identity.fingerprint, nA, s.nB)
        Core.ask(Prompt(pairId, s.name, code, "wants to pair. Check that both screens show this code.") { accept, remember ->
            s.accepted = accept
            s.remember = remember
            s.answered.countDown()
        })
        return Reply.status(204)
    }

    fun confirm(req: Request): Reply {
        val body = req.json(4096)
        val (pairId, s) = session(req, body) ?: return Reply.status(403)
        if (!s.revealed) return Reply.status(403)
        s.answered.await(55, TimeUnit.SECONDS)
        sessions.remove(pairId)
        if (s.accepted) {
            Core.trust.approve(Trusted(s.peerId, s.name, s.os, s.ip, Protocol.API_PORT), s.remember)
            Core.changed()
        }
        return Reply.json(JSONObject().put("accepted", s.accepted))
    }

    /** Initiator side. */
    fun pair(peer: Peer) {
        Core.io.execute {
            try {
                val client = HttpClient(Core.identity)
                val fpA = Core.identity.fingerprint
                val fpB = Protocol.unb64(peer.id)
                val nA = Protocol.random(32)
                val start = client.request(peer.host, peer.port, peer.id, "POST", "/v1/pair/start", JSONObject()
                    .put("name", Core.settings.deviceName).put("os", "android")
                    .put("commit", Protocol.b64(Protocol.commitment(fpA, nA))))
                if (start.status != 200) throw IOException("Pairing refused (${start.status})")
                val pairId = start.json().getString("pairId")
                val nB = Protocol.unb64(start.json().getString("nB"))
                val reveal = client.request(peer.host, peer.port, peer.id, "POST", "/v1/pair/reveal",
                    JSONObject().put("pairId", pairId).put("nA", Protocol.b64(nA)))
                if (reveal.status != 204) throw IOException("Pairing refused (${reveal.status})")
                val code = Protocol.sasCode(fpA, fpB, nA, nB)
                Core.ask(Prompt("out-$pairId", peer.name, code, "Check that both screens show this code.") { accept, remember ->
                    if (accept) confirmOut(client, peer, pairId, remember)
                })
            } catch (e: Exception) {
                Core.toast("Pairing failed: ${e.message}")
            }
        }
    }

    private fun confirmOut(client: HttpClient, peer: Peer, pairId: String, remember: Boolean) {
        Core.io.execute {
            try {
                val response = client.request(peer.host, peer.port, peer.id, "POST", "/v1/pair/confirm",
                    JSONObject().put("pairId", pairId).put("trust", remember), 70_000)
                if (response.status == 200 && response.json().optBoolean("accepted")) {
                    Core.trust.approve(Trusted(peer.id, peer.name, peer.os, peer.host, peer.port), remember)
                    Core.toast("Paired with ${peer.name}")
                    Core.changed()
                } else {
                    Core.toast("${peer.name} did not accept")
                }
            } catch (e: Exception) {
                Core.toast("Pairing failed: ${e.message}")
            }
        }
    }
}
