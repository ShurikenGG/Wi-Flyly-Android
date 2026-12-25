package com.wiflyly.storage

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.IOException

class MediaStoreSaver(private val context: Context, private val flatMode: () -> Boolean) {
    private class Target(val collection: Uri, val folder: String)

    fun mimeFor(name: String): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            ?: if (name.endsWith(".apk", true)) APK else "application/octet-stream"

    private fun target(segments: List<String>, mime: String): Target {
        val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
        val downloads = MediaStore.Downloads.getContentUri(volume)
        val root = "${Environment.DIRECTORY_DOWNLOADS}/Wi-Flyly"
        val tree = segments.dropLast(1).joinToString("") { "/$it" }
        // Folder transfers and flat mode stay together under Download/Wi-Flyly.
        if (tree.isNotEmpty() || flatMode()) return Target(downloads, "$root$tree")
        val name = segments.last().lowercase()
        return when {
            mime.startsWith("image/") -> Target(
                MediaStore.Images.Media.getContentUri(volume), "${Environment.DIRECTORY_PICTURES}/Wi-Flyly/Images")
            mime.startsWith("video/") -> Target(
                MediaStore.Video.Media.getContentUri(volume), "${Environment.DIRECTORY_MOVIES}/Wi-Flyly/Videos")
            mime.startsWith("audio/") -> Target(
                MediaStore.Audio.Media.getContentUri(volume), "${Environment.DIRECTORY_MUSIC}/Wi-Flyly/Audio")
            mime == APK || name.endsWith(".apk") -> Target(downloads, "$root/APKs")
            mime.startsWith("text/") || DOCUMENTS.any { name.endsWith(".$it") } -> Target(downloads, "$root/Documents")
            else -> Target(downloads, "$root/Other")
        }
    }

    /** Inserts a pending item. It stays hidden from other apps until [publish]. */
    fun create(path: String): Uri {
        val segments = PathSanitizer.segments(path)
        val mime = mimeFor(segments.last())
        val target = target(segments, mime)
        val folder = target.folder + "/"
        val name = PathSanitizer.unique(segments.last()) { exists(target.collection, folder, it) }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        return context.contentResolver.insert(target.collection, values)
            ?: throw IOException("Could not create $name")
    }

    private fun exists(collection: Uri, folder: String, name: String): Boolean =
        context.contentResolver.query(
            collection, arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME}=?",
            arrayOf(folder, name), null
        )?.use { it.count > 0 } ?: false

    fun open(uri: Uri, mode: String): ParcelFileDescriptor =
        context.contentResolver.openFileDescriptor(uri, mode) ?: throw IOException("Cannot open file")

    fun length(uri: Uri): Long = try {
        open(uri, "r").use { it.statSize.coerceAtLeast(0) }
    } catch (e: Exception) {
        -1L
    }

    fun publish(uri: Uri) {
        val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        if (context.contentResolver.update(uri, values, null, null) != 1) throw IOException("Could not publish file")
    }

    fun delete(uri: Uri) {
        runCatching { context.contentResolver.delete(uri, null, null) }
    }

    private companion object {
        const val APK = "application/vnd.android.package-archive"
        val DOCUMENTS = listOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp", "txt", "md", "csv", "rtf", "epub")
    }
}
