package dev.sona.recorder

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore.MediaColumns
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class DownloadTest {
    private class Downloads(val output: File, val corrupt: Boolean) : ContentProvider() {
        var published = false
        var name = ""
        var deletes = 0
        override fun onCreate() = true
        override fun getType(uri: Uri) = "audio/x-wav"
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                           selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri {
            check(values?.getAsInteger(MediaColumns.IS_PENDING) == 1)
            name = checkNotNull(values).getAsString(MediaColumns.DISPLAY_NAME)
            return Uri.withAppendedPath(uri, "1")
        }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            if (mode == "r" && corrupt) RandomAccessFile(output, "rw").use {
                it.seek(it.length() - 3)
                it.write(73)
            }
            return ParcelFileDescriptor.open(output, ParcelFileDescriptor.parseMode(mode))
        }
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
            check(values?.getAsInteger(MediaColumns.IS_PENDING) == 0)
            published = true
            return 1
        }
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
            deletes++
            return if (output.delete()) 1 else 0
        }
    }

    private fun sandbox(corrupt: Boolean = false, run: (Context, Downloads, Take, File) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(base.cacheDir.toPath(), "downloads-").toFile()
        val fake = Downloads(File(root, "copy"), corrupt)
        fake.attachInfo(base, ProviderInfo().apply { authority = "media" })
        val resolver = ContentResolver.wrap(fake)
        val ctx = object : ContextWrapper(base) {
            override fun getFilesDir() = File(root, "files")
            override fun getCacheDir() = File(root, "cache")
            override fun getContentResolver() = resolver
        }
        try {
            val t = Store.newTake(Config()).copy(title = "Интервью", frames = 131073)
            val file = File(Store.raw(ctx, t.id).parentFile, t.basename + ".wav")
            file.outputStream().use {
                it.write(AudioFiles.waveCaptureHeader(48000, 1, t.frames))
                it.write(ByteArray(t.frames.toInt() * 4))
            }
            val saved = file.readBytes()
            run(ctx, fake, t, file)
            assertArrayEquals(saved, file.readBytes())
            assertFalse(File(ctx.cacheDir, "share").exists())
        } finally {
            assertTrue(root.deleteRecursively())
        }
    }

    @Test fun downloadsOriginalWithoutAnExtraFile() = sandbox { ctx, fake, t, file ->
        val progress = mutableSetOf<Long>()
        Store.downloadOriginal(ctx, t) { _, done, total -> if (done in 1 until total) progress += done }
        assertTrue(fake.published)
        assertEquals(0, fake.deletes)
        assertEquals("Интервью.wav", fake.name)
        assertArrayEquals(file.readBytes(), fake.output.readBytes())
        assertTrue(progress.isNotEmpty())
    }

    @Test fun sameLengthCorruptionMustNotBecomePublic() = sandbox(corrupt = true) { ctx, fake, _, file ->
        assertTrue(runCatching { Store.download(ctx, file) }.isFailure)
        assertEquals(1, fake.deletes)
        assertFalse(fake.published)
        assertFalse(fake.output.exists())
    }

    @Test fun cancellingWhileVerifyingUnpublishesThePartialFile() = sandbox { ctx, fake, _, file ->
        val error = runCatching {
            Store.download(ctx, file) { stage, done, _ ->
                if (done > 0 && stage == "Проверяю копию") throw CancellationException()
            }
        }.exceptionOrNull()
        assertTrue(error is CancellationException)
        assertFalse(fake.output.exists())
        assertFalse(fake.published)
        assertEquals(1, fake.deletes)
    }

    @Test fun brokenInputIsRejectedBeforeInsert() = sandbox { ctx, fake, t, _ ->
        assertTrue(runCatching { Store.downloadOriginal(ctx, t.copy(frames = 4)) }.isFailure)
        assertFalse(fake.output.exists())
        assertEquals("", fake.name)
    }
}
