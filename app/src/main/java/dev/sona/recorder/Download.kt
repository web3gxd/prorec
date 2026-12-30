package dev.sona.recorder

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import java.io.File
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest

private const val DIRECTORY = "Download/prorec"
private val downloads = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
private fun outgoing(ctx: Context) = File(ctx.filesDir, "publishing")

/** Called once on cold start, before any new exports. Only our private row IDs are candidates. */
internal fun recoverDownloads(ctx: Context) {
    val cr = ctx.contentResolver
    for (entry in outgoing(ctx).listFiles().orEmpty()) {
        val id = entry.name.toLongOrNull()?.takeIf { it > 0 } ?: continue
        val uri = ContentUris.withAppendedId(downloads, id)
        try {
            val columns = arrayOf(MediaColumns.IS_PENDING, MediaColumns.OWNER_PACKAGE_NAME, MediaColumns.RELATIVE_PATH)
            val rows = if (Build.VERSION.SDK_INT >= 30) {
                val options = Bundle().apply {
                    putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                }
                cr.query(uri, columns, options, null)
            } else {
                @Suppress("DEPRECATION") // The bundle option is only available from Android 11.
                cr.query(MediaStore.setIncludePending(uri), columns, null, null, null)
            }
            val ours = rows?.use {
                it.moveToFirst() && it.getInt(0) == 1 && it.getString(1) == ctx.packageName &&
                    it.getString(2)?.trimEnd('/') == DIRECTORY
            } ?: continue
            if (!ours || cr.delete(uri, "${MediaColumns.IS_PENDING} = 1", null) > 0) entry.delete()
        } catch (_: Exception) {
            // The provider can be offline. Never block recovery of an interrupted recording.
        }
    }
}

/** Only a verified file becomes visible in Downloads. The producer may be a WAV renderer or a ZIP writer. */
internal fun publishDownload(
    ctx: Context, name: String, progress: ExportProgress, expected: Long? = null, write: (OutputStream) -> Unit
) {
    val cr = ctx.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, when (name.substringAfterLast('.')) {
            "mp4" -> "video/mp4"
            "zip" -> "application/zip"
            "opus" -> "audio/ogg"
            "flac" -> "audio/flac"
            else -> "audio/x-wav"
        })
        put(MediaStore.MediaColumns.RELATIVE_PATH, DIRECTORY)
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val directory = outgoing(ctx)
    check(directory.isDirectory || directory.mkdirs()) { "Не удалось подготовить загрузку" }
    val uri = checkNotNull(cr.insert(downloads, values))
    val entry = File(directory, ContentUris.parseId(uri).toString())
    try {
        check(entry.createNewFile()) { "Не удалось зарегистрировать загрузку" }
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
        runCatching {
            if (cr.delete(uri, "${MediaColumns.IS_PENDING} = 1", null) > 0) entry.delete()
        }
        throw e
    }
    entry.delete()
}
