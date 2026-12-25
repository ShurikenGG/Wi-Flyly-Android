package com.wiflyly.storage

import java.text.Normalizer

object PathSanitizer {
    private val reserved = Regex("(?i)^(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(\\..*)?$")
    private val forbidden = Regex("[\\u0000-\\u001f\\u007f<>:\"|?*]")

    /** Splits a sender's path into safe segments. Throws on absolute paths and "..". */
    fun segments(path: String): List<String> {
        val unified = Normalizer.normalize(path, Normalizer.Form.NFC).replace('\\', '/')
        require(!unified.startsWith("/") && !Regex("^[A-Za-z]:.*").matches(unified)) { "Absolute path" }
        val parts = unified.split('/').filter { it.isNotEmpty() && it != "." }
        require(parts.isNotEmpty() && parts.size <= 16) { "Bad path" }
        return parts.map { clean(it) }
    }

    private fun clean(raw: String): String {
        require(raw != "..") { "Path traversal" }
        var name = raw.replace(forbidden, "_").trim().trimEnd('.', ' ')
        if (name.isEmpty()) name = "file"
        if (reserved.matches(name)) name = "_$name"
        return truncate(name, 200)
    }

    private fun truncate(name: String, maxBytes: Int): String {
        if (name.toByteArray().size <= maxBytes) return name
        val dot = name.lastIndexOf('.')
        val ext = if (dot > 0 && name.length - dot <= 16) name.substring(dot) else ""
        var stem = name.removeSuffix(ext)
        while (stem.isNotEmpty() && (stem + ext).toByteArray().size > maxBytes) {
            stem = stem.dropLast(if (stem.last().isLowSurrogate()) 2 else 1)
        }
        return stem + ext
    }

    fun unique(name: String, taken: (String) -> Boolean): String {
        if (!taken(name)) return name
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var n = 1
        while (taken("$stem ($n)$ext")) n++
        return "$stem ($n)$ext"
    }
}
