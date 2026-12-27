package dev.sona.recorder

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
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
        var owner: String? = null
        var path = "Download/prorec/"
        var offline = false
        var publishDuringDelete = false
        override fun onCreate() = true
        override fun getType(uri: Uri) = "audio/x-wav"
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                           selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
            check(!offline)
            check(uri.lastPathSegment == "1")
            val columns = checkNotNull(projection)
            return MatrixCursor(columns).apply {
                if (output.exists()) addRow(columns.map {
                    when (it) {
                        MediaColumns.IS_PENDING -> if (published) 0 else 1
                        MediaColumns.RELATIVE_PATH -> path
                        MediaColumns.OWNER_PACKAGE_NAME -> owner
                        else -> error("Unexpected column $it")
                    }
                })
            }
        }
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
            check(!offline)
            if (publishDuringDelete) published = true
            if (published && selection?.contains(MediaColumns.IS_PENDING) == true) return 0
            deletes++
            return if (output.delete()) 1 else 0
        }
    }

    private fun sandbox(corrupt: Boolean = false, free: Long? = null, run: (Context, Downloads, Take, File) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(base.cacheDir.toPath(), "downloads-").toFile()
        val fake = Downloads(File(root, "copy"), corrupt)
        fake.owner = base.packageName
        fake.attachInfo(base, ProviderInfo().apply { authority = "media" })
        val resolver = ContentResolver.wrap(fake)
        val ctx = object : ContextWrapper(base) {
            override fun getFilesDir() = File(root, "files")
            private fun volume(name: String) = object : File(root, name) {
                override fun getUsableSpace() = free ?: super.getUsableSpace()
            }
            override fun getCacheDir(): File = volume("cache")
            override fun getExternalFilesDir(type: String?): File = volume("external")
            override fun getContentResolver() = resolver
        }
        try {
            val t = Store.newTake(Config()).copy(title = "Интервью", frames = 131073)
            val file = File(Store.raw(ctx, t.id).parentFile, t.basename + ".wav")
            file.outputStream().use {
                it.write(AudioFiles.waveCaptureHeader(48000, 1, t.frames))
                it.write(ByteArray(t.frames.toInt() * 4))
            }
            File(file.parentFile, "take.json").writeText(t.json().toString())
            val saved = file.readBytes()
            run(ctx, fake, t, file)
            assertArrayEquals(saved, file.readBytes())
            assertFalse(File(ctx.cacheDir, "share").exists())
        } finally {
            assertTrue(root.deleteRecursively())
        }
    }

    @Test fun wavMixCanGoStraightToDownloadsWithoutStagingTheEntireTake() {
        for (format in listOf("WAV16", "WAV24", "WAV32")) sandbox { ctx, fake, t, _ ->
            val voiced = t.copy(offset = 2f)
            Store.downloadExport(ctx, voiced, processed = true, fmt = format)
            assertTrue(fake.published)
            assertEquals("Интервью_mix.wav", fake.name)
            assertTrue(AudioFiles.verify(fake.output, format, 48000, 1, t.frames))
        }
    }

    @Test fun resolveBundleHasMatchingAudioAndMarksEvenWithNoShareCache() {
        for (mix in listOf(false, true)) sandbox { ctx, fake, t, original ->
            val marked = t.copy(marks = listOf(Mark(48000, "Сцена 2", "note"), Mark(96000, "Тихо", "auto")))
            Store.downloadExport(ctx, marked, processed = mix, resolve = true, fmt = "WAV24")
            assertTrue(fake.published)
            val base = if (mix) "Интервью_mix" else "Интервью"
            assertEquals("${base}_Resolve.zip", fake.name)
            java.util.zip.ZipFile(fake.output).use { zip ->
                assertEquals(3, zip.size())
                val media = checkNotNull(zip.getEntry("$base.wav"))
                val audio = zip.getInputStream(media).use { it.readBytes() }
                if (!mix) assertArrayEquals(original.readBytes(), audio) else {
                    val rendered = File(fake.output.parentFile, "probe.wav").apply { writeBytes(audio) }
                    assertTrue(AudioFiles.verify(rendered, "WAV24", 48000, 1, t.frames))
                }
                val xml = zip.getInputStream(zip.getEntry("$base.xml")).bufferedReader().use { it.readText() }
                assertTrue(xml.contains("Сцена 2"))
                assertFalse(xml.contains("Тихо"))
                assertTrue(xml.contains("prorec audio ${media.size} ${media.crc.toString(16).padStart(8, '0')}"))
                assertTrue(zip.getEntry("$base.edl").size > 0)
            }
        }
    }

    @Test fun incompleteMixIsNeverPublished() {
        for (resolve in listOf(false, true)) {
            sandbox(corrupt = true) { ctx, fake, t, _ ->
                assertTrue(runCatching {
                    Store.downloadExport(ctx, t, processed = true, resolve = resolve, fmt = "WAV16")
                }.isFailure)
                assertFalse(fake.published)
                assertEquals(1, fake.deletes)
                assertFalse(fake.output.exists())
            }
            sandbox { ctx, fake, t, _ ->
                val problem = runCatching {
                    Store.downloadExport(ctx, t, processed = true, resolve = resolve, fmt = "WAV24") { stage, done, _ ->
                        if (stage == "Обрабатываю звук" && done > 0) throw CancellationException()
                    }
                }.exceptionOrNull()
                assertTrue(problem is CancellationException)
                assertFalse(fake.published)
                assertFalse(fake.output.exists())
            }
        }
    }

    @Test fun nonSilentStereoDownloadsMatchTheSameShareRenderer() {
        for (format in listOf("WAV16", "WAV24", "WAV32", "FLAC")) sandbox { ctx, fake, _, _ ->
            val t = Store.newTake(Config(channels = 2)).copy(title = "Репортаж", frames = 10001, offset = 4f)
            val file = File(Store.raw(ctx, t.id).parentFile, t.basename + ".wav")
            file.outputStream().buffered().use { out ->
                out.write(AudioFiles.waveCaptureHeader(48000, 2, t.frames))
                val bytes = java.nio.ByteBuffer.allocate(t.frames.toInt() * 8).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                for (n in 0 until t.frames.toInt()) {
                    bytes.putFloat((n % 400 - 200) / 800f)
                    bytes.putFloat((n % 300 - 150) / -1200f)
                }
                out.write(bytes.array())
            }
            val saved = file.readBytes()
            Store.downloadExport(ctx, t, processed = true, fmt = format)
            assertTrue(fake.published)
            assertTrue(AudioFiles.verify(fake.output, format, 48000, 2, t.frames))
            val render = File(fake.output.parentFile, "render")
            TakeStream(file, t, mix = true).use { signal ->
                AudioFiles.encodePcm(file, render, format, 48000, 2, t.frames) { buffer, count ->
                    signal.read(buffer, count)
                }
            }
            assertArrayEquals(render.readBytes(), fake.output.readBytes())
            assertArrayEquals(saved, file.readBytes())
            assertTrue(File(ctx.cacheDir, "source").listFiles().isNullOrEmpty())
        }
    }

    @Test fun shortSpaceIsCaughtBeforeDecodingOrInsertingAnything() {
        for (mix in listOf(false, true)) for (archive in listOf(false, true)) {
            sandbox(free = 60000L) { ctx, fake, t, _ ->
                val phases = mutableSetOf<String>()
                val error = runCatching {
                    Store.downloadExport(ctx, t, processed = mix, resolve = archive, fmt = "WAV16") { stage, _, _ ->
                        phases += stage
                    }
                }.exceptionOrNull()
                assertNotNull(error)
                assertTrue(error?.message.orEmpty().contains("места"))
                assertFalse("Обрабатываю звук" in phases)
                assertFalse("Проверяю исходник" in phases)
                assertFalse(fake.published)
                assertEquals("", fake.name)
                assertFalse(fake.output.exists())
            }
        }
    }

    @Test fun smallerWavCanFitEvenWhenTheRawCopyCannot() = sandbox(free = 300000L) { ctx, fake, t, _ ->
        Store.downloadExport(ctx, t, processed = true, fmt = "WAV16")
        assertTrue(fake.published)
        assertEquals(44 + 2 * t.frames, fake.output.length())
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

    private class ProcessStopped : Error()

    private fun interrupt(ctx: Context, file: File) {
        val error = runCatching {
            Store.download(ctx, file) { stage, done, _ ->
                if (done > 0 && stage == "Проверяю копию") throw ProcessStopped()
            }
        }.exceptionOrNull()
        assertTrue(error is ProcessStopped)
    }

    @Test fun startupCleansAnInterruptedDownloadButNeverTouchesTheOriginal() = sandbox { ctx, fake, _, file ->
        interrupt(ctx, file)
        assertTrue(fake.output.exists())
        assertFalse(fake.published)
        Store.recover(ctx)
        assertEquals(1, fake.deletes)
        assertFalse(fake.output.exists())
        Store.recover(ctx)
        assertEquals(1, fake.deletes)
    }

    @Test fun aPublishedFileOrAnUnrelatedRowIsNeverRemovedOnRestart() {
        for (case in 0..3) sandbox { ctx, fake, _, file ->
            interrupt(ctx, file)
            when (case) {
                0 -> fake.published = true
                1 -> fake.owner = "dev.example.different"
                2 -> fake.path = "Download/another/"
                3 -> fake.owner = null
            }
            Store.recover(ctx)
            assertEquals(0, fake.deletes)
            assertArrayEquals(file.readBytes(), fake.output.readBytes())
        }
    }

    @Test fun restartRetriesCleanupOnlyForARecordedFailedCopy() = sandbox { ctx, fake, _, file ->
        interrupt(ctx, file)
        fake.offline = true
        Store.recover(ctx)
        assertTrue(fake.output.exists())
        fake.offline = false
        Store.recover(ctx)
        assertEquals(1, fake.deletes)
        assertFalse(fake.output.exists())
        fake.output.writeBytes(byteArrayOf(1))
        Store.recover(ctx)
        assertEquals(1, fake.deletes)
        assertTrue(fake.output.exists())
    }

    @Test fun publicationWinningTheCleanupRaceKeepsTheFile() = sandbox { ctx, fake, _, file ->
        interrupt(ctx, file)
        fake.publishDuringDelete = true
        Store.recover(ctx)
        assertTrue(fake.published)
        assertArrayEquals(file.readBytes(), fake.output.readBytes())
    }

    @Test fun failedImmediateCleanupIsRetriedOnStartup() = sandbox { ctx, fake, _, file ->
        fake.offline = true
        val error = runCatching {
            Store.download(ctx, file) { stage, done, _ ->
                if (done > 0 && stage == "Проверяю копию") throw CancellationException()
            }
        }.exceptionOrNull()
        assertTrue(error is CancellationException)
        assertTrue(fake.output.exists())
        fake.offline = false
        Store.recover(ctx)
        assertFalse(fake.output.exists())
    }

    @Test fun brokenInputIsRejectedBeforeInsert() = sandbox { ctx, fake, t, _ ->
        assertTrue(runCatching { Store.downloadOriginal(ctx, t.copy(frames = 4)) }.isFailure)
        assertFalse(fake.output.exists())
        assertEquals("", fake.name)
    }
}
