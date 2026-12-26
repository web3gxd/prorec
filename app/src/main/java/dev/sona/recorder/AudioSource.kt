package dev.sona.recorder

import android.content.ContentResolver
import android.content.Context
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/**
 * Keep the descriptor open while the reader owns a path to it. A provider may expose a pipe
 * or prevent reopening its descriptor. Spool only that provider's single encoded file.
 */
internal fun <T> withSource(
    ctx: Context, t: Take, checkRunning: () -> Unit = {}, useSource: (File) -> T
): T {
    val uri = Store.original(ctx, t)
    checkRunning()
    if (uri.scheme == ContentResolver.SCHEME_FILE) return useSource(File(checkNotNull(uri.path)))
    if (uri.scheme != ContentResolver.SCHEME_CONTENT) throw FileNotFoundException("Запись недоступна")
    val fd = ctx.contentResolver.openFileDescriptor(uri, "r") ?: throw FileNotFoundException()
    return fd.use {
        fun checkLength(size: Long) {
            check(t.audioBytes == 0L || size == t.audioBytes) { "Размер исходника изменился" }
        }
        if (fd.statSize >= 0L) checkLength(fd.statSize)
        val link = File("/proc/self/fd/${fd.fd}")
        val seekable = runCatching {
            fd.statSize > 0 && Os.lseek(fd.fileDescriptor, 0, OsConstants.SEEK_SET) == 0L &&
                link.inputStream().use { input -> input.channel.size() == fd.statSize }
        }.getOrDefault(false)
        if (seekable) return@use useSource(link)
        val cache = File(ctx.cacheDir, "source").apply { mkdirs() }
        val copy = File.createTempFile("input-", "." + t.ext, cache)
        try {
            ParcelFileDescriptor.AutoCloseInputStream(fd).use { input ->
                copy.outputStream().use { out -> input.copyAudio(out) { checkRunning() } }
            }
            checkLength(copy.length())
            checkRunning()
            useSource(copy)
        } finally {
            copy.delete()
        }
    }
}

internal fun InputStream.copyAudio(out: OutputStream, progress: (Long) -> Unit): Long {
    val block = ByteArray(256 * 1024)
    var total = 0L
    while (true) {
        val count = read(block)
        if (count < 0) return total
        check(count > 0) { "Не удалось прочитать аудио" }
        out.write(block, 0, count)
        total += count
        progress(total)
    }
}

/** Re-read the destination before exposing a download or removing a local master. */
internal fun digest(input: InputStream, size: Long, out: OutputStream? = null, progress: (Long) -> Unit = {}): ByteArray {
    val hash = MessageDigest.getInstance("SHA-256")
    val block = ByteArray(256 * 1024)
    var count = 0L
    while (true) {
        val n = input.read(block)
        if (n < 0) break
        count += n
        check(n > 0 && count <= size)
        hash.update(block, 0, n)
        out?.write(block, 0, n)
        progress(count)
    }
    check(count == size)
    return hash.digest()
}
