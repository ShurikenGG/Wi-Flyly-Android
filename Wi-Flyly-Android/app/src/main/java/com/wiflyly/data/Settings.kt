package com.wiflyly.data

import android.content.Context
import android.os.Build

class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var deviceName: String
        get() = prefs.getString("name", null)?.takeIf { it.isNotBlank() } ?: Build.MODEL
        set(value) = prefs.edit().putString("name", value.take(40)).apply()

    var flatMode: Boolean
        get() = prefs.getBoolean("flat", false)
        set(value) = prefs.edit().putBoolean("flat", value).apply()

    /** "system", "light", "dark" or "amoled". */
    var theme: String
        get() = prefs.getString("theme", "system") ?: "system"
        set(value) = prefs.edit().putString("theme", value).apply()
}
