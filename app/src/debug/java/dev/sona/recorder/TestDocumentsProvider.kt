package dev.sona.recorder

import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import java.io.File
import java.io.FileNotFoundException

class TestDocumentsProvider : DocumentsProvider() {
    private val tree = Regex("sona-saf-[a-f0-9-]{36}")
    private val name = Regex("(SONA|prorec)_[0-9_]{10,30}\\.(wav|flac|(sona|prorec)\\.json)")
    override fun onCreate() = true

    // Nothing to browse in the system picker, even on a debug build.
    override fun queryRoots(projection: Array<out String>?) =
        MatrixCursor(projection ?: arrayOf(Root.COLUMN_ROOT_ID))

    private fun file(id: String): File {
        val parts = id.split('/')
        if (!tree.matches(parts.first()) || parts.size > 2 || parts.size == 2 && !name.matches(parts.last()))
            throw FileNotFoundException()
        val path = File(checkNotNull(context).cacheDir.canonicalFile, id)
        if (path.canonicalFile != path) throw FileNotFoundException()
        return path
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String) =
        file(documentId).parentFile == file(parentDocumentId)

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        val id = "$parentDocumentId/$displayName"
        if (!file(parentDocumentId).isDirectory || !file(id).createNewFile()) throw FileNotFoundException()
        return id
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        val target = file(documentId)
        if (!target.isFile) throw FileNotFoundException()
        return ParcelFileDescriptor.open(target, ParcelFileDescriptor.parseMode(mode))
    }

    private fun rows(projection: Array<out String>?, ids: List<String>): MatrixCursor {
        val cursor = MatrixCursor(projection ?: arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME))
        for (id in ids) {
            val target = file(id)
            if (!target.exists()) throw FileNotFoundException()
            cursor.addRow(cursor.columnNames.map { column ->
                when (column) {
                    Document.COLUMN_DOCUMENT_ID -> id
                    Document.COLUMN_DISPLAY_NAME -> target.name
                    Document.COLUMN_SIZE -> target.length()
                    Document.COLUMN_MIME_TYPE -> when {
                        target.isDirectory -> Document.MIME_TYPE_DIR
                        target.extension == "json" -> "application/json"
                        else -> "audio/${target.extension}"
                    }
                    else -> null
                }
            })
        }
        return cursor
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?) =
        rows(projection, listOf(documentId))

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?) =
        rows(projection, file(parentDocumentId).list().orEmpty().filter(name::matches).map { "$parentDocumentId/$it" })
}
