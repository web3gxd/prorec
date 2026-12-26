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
    companion object {
        @Volatile var beforeWrite: ((File) -> Unit)? = null
    }
    private val tree = Regex("sona-saf-[a-f0-9-]{36}")
    private val name = Regex("(SONA|prorec)_[0-9_]{10,30}\\.(wav|flac|(sona|prorec)(\\.previous)?\\.json)")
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
        if ('w' in mode) beforeWrite?.invoke(target)
        if (mode.contains('w') && target.name.endsWith(".prorec.json") &&
            File(target.parentFile, "fail-after-truncate").exists()) {
            target.writeBytes(byteArrayOf())
            throw FileNotFoundException("Simulated interruption")
        }
        if (mode == "r" && target.extension == "wav" && File(target.parentFile, "corrupt-wave").exists()) {
            java.io.RandomAccessFile(target, "rw").use { it.writeByte(0) }
        }
        if (mode == "r" && target.extension in setOf("wav", "flac") && File(target.parentFile, "pipe-wave").exists()) {
            val pipe = ParcelFileDescriptor.createReliablePipe()
            kotlin.concurrent.thread(name = "test document stream") {
                runCatching {
                    ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { sink ->
                        target.inputStream().use { it.copyTo(sink) }
                    }
                }
            }
            return pipe[0]
        }
        return ParcelFileDescriptor.open(target, ParcelFileDescriptor.parseMode(mode))
    }

    override fun deleteDocument(documentId: String) {
        val target = file(documentId)
        if (!target.isFile || !target.delete()) throw FileNotFoundException()
    }

    private fun rows(projection: Array<out String>?, ids: List<String>): MatrixCursor {
        val cursor = MatrixCursor(projection ?: arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME))
        for (id in ids) {
            val target = file(id)
            if (!target.exists()) throw FileNotFoundException()
            cursor.addRow(cursor.columnNames.map { column ->
                when (column) {
                    Document.COLUMN_DOCUMENT_ID -> id
                    Document.COLUMN_DISPLAY_NAME -> if (target.extension == "wav" &&
                        File(target.parentFile, "rename-wave").exists()) "renamed.wav" else target.name
                    Document.COLUMN_SIZE -> if (File(target.parentFile, "no-size").exists()) null else target.length()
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
