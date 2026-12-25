package com.wiflyly.transfer

import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.wiflyly.Core
import java.io.File
import java.util.UUID

/** Turns content URIs from pickers and the share sheet into sendable files. */
object Sources {
    fun describe(uri: Uri, index: Int): OutFile {
        val resolver = Core.app.contentResolver
        var name: String? = null
        var size = -1L
        var modified = 0L
        runCatching {
            resolver.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    c.getColumnIndex(OpenableColumns.DISPLAY_NAME).let { if (it >= 0) name = c.getString(it) }
                    c.getColumnIndex(OpenableColumns.SIZE).let { if (it >= 0 && !c.isNull(it)) size = c.getLong(it) }
                    c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED).let { if (it >= 0) modified = c.getLong(it) }
                }
            }
        }
        if (size < 0) size = resolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L
        var source = uri
        val finalName = (name ?: uri.lastPathSegment ?: "file").substringAfterLast('/')
        if (size < 0) {
            // Some providers stream without a length, so keep a temporary copy.
            val copy = File(Core.app.cacheDir, UUID.randomUUID().toString())
            resolver.openInputStream(uri)!!.use { input -> copy.outputStream().use { input.copyTo(it) } }
            source = Uri.fromFile(copy)
            size = copy.length()
        }
        return OutFile("f$index", source, finalName, size, modified)
    }

    fun tree(tree: Uri): List<OutFile> {
        val out = ArrayList<OutFile>()
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val rootName = describe(DocumentsContract.buildDocumentUriUsingTree(tree, rootId), 0).path
        walk(tree, rootId, rootName, out, 0)
        return out
    }

    private fun walk(tree: Uri, documentId: String, prefix: String, out: MutableList<OutFile>, depth: Int) {
        if (depth > 12 || out.size > 5_000) return
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, documentId)
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED)
        Core.app.contentResolver.query(children, columns, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)
                val name = c.getString(1) ?: continue
                if (c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) {
                    walk(tree, id, "$prefix/$name", out, depth + 1)
                } else {
                    val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                    out.add(OutFile("f${out.size}", uri, "$prefix/$name", c.getLong(3), c.getLong(4)))
                }
            }
        }
    }
}
