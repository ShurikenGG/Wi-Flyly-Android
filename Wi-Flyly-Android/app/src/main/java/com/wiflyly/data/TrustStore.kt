package com.wiflyly.data

import android.content.Context
import org.json.JSONObject

data class Trusted(val id: String, val name: String, val os: String, val host: String, val port: Int)

/** Trusted devices are persisted; session approvals last until the process ends. */
class TrustStore(context: Context) {
    private val prefs = context.getSharedPreferences("trust", Context.MODE_PRIVATE)
    private val session = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun isTrusted(id: String) = prefs.contains(id)
    fun isPaired(id: String) = isTrusted(id) || session.contains(id)

    fun approve(device: Trusted, remember: Boolean) {
        session.add(device.id)
        if (remember) save(device)
    }

    fun seen(id: String, host: String, port: Int) {
        val old = get(id) ?: return
        if (old.host != host || old.port != port) save(old.copy(host = host, port = port))
    }

    private fun save(d: Trusted) {
        val json = JSONObject().put("name", d.name).put("os", d.os).put("host", d.host).put("port", d.port)
        prefs.edit().putString(d.id, json.toString()).apply()
    }

    fun get(id: String): Trusted? = prefs.getString(id, null)?.let {
        val o = JSONObject(it)
        Trusted(id, o.optString("name"), o.optString("os"), o.optString("host"), o.optInt("port"))
    }

    fun all(): List<Trusted> = prefs.all.keys.mapNotNull { get(it) }

    fun forget(id: String) {
        session.remove(id)
        prefs.edit().remove(id).apply()
    }
}
