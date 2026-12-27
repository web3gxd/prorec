package dev.sona.recorder

import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest

/** Only a verified file becomes visible in Downloads. The producer may be a WAV renderer or a ZIP writer. */
internal fun publishDownload(
    ctx: Context, name: String, progress: ExportProgress, expected: Long? = null, write: (OutputStream) -> Unit
) {
    val cr = ctx.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, when (name.substringAfterLast('.')) {
            "zip" -> "application/zip"
            "flac" -> "audio/flac"
            else -> "audio/x-wav"
        })
        put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/prorec")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val uri = checkNotNull(cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
    try {
        val hash = MessageDigest.getInstance("SHA-256")
        var size = 0L
        checkNotNull(cr.openOutputStream(uri)).use { output ->
            val counter = object : DigestOutputStream(output, hash) {
                override fun write(b: Int) {
                    super.write(b)
                    size++
                }
                override fun write(b: ByteArray, off: Int, len: Int) {
                    super.write(b, off, len)
                    size += len
                }
            }
            counter.buffered(128 * 1024).use(write)
        }
        check(size > 0 && (expected == null || size == expected)) { "Неполный файл" }
        val stored = checkNotNull(cr.openInputStream(uri)).use { input ->
            digest(input, size) { progress("Проверяю копию", it, size) }
        }
        check(hash.digest().contentEquals(stored)) { "Копия не совпадает с исходником" }
        progress("Публикую файл", size, size)
        values.clear()
        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        check(cr.update(uri, values, null, null) > 0)
    } catch (e: Exception) {
        runCatching { cr.delete(uri, null, null) }
        throw e
    }
}
