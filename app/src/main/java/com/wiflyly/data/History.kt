package com.wiflyly.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class Entry(val name: String, val peer: String, val incoming: Boolean, val time: Long, val size: Long, val uri: String)

class History(context: Context) {
    private val prefs = context.getSharedPreferences("history", Context.MODE_PRIVATE)

    @Synchronized
    fun add(e: Entry) {
        val list = (listOf(e) + all()).take(100)
        val array = JSONArray()
        list.forEach {
            array.put(JSONObject().put("name", it.name).put("peer", it.peer).put("in", it.incoming)
                .put("time", it.time).put("size", it.size).put("uri", it.uri))
        }
        prefs.edit().putString("entries", array.toString()).apply()
    }

    @Synchronized
    fun all(): List<Entry> {
        val array = JSONArray(prefs.getString("entries", "[]"))
        return (0 until array.length()).map {
            val o = array.getJSONObject(it)
            Entry(o.optString("name"), o.optString("peer"), o.optBoolean("in"), o.optLong("time"), o.optLong("size"), o.optString("uri"))
        }
    }

    @Synchronized
    fun clear() = prefs.edit().remove("entries").apply()
}
