package dev.sona.recorder

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.system.Os
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class CaptureFilesTest {
    private fun sandbox(block: (Context) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(base.cacheDir.toPath(), "capture-files-").toFile()
        val previous = Session.status.value
        try {
            block(object : ContextWrapper(base) {
                override fun getFilesDir() = File(root, "files")
                override fun getCacheDir() = File(root, "cache")
            })
        } finally {
            Session.status.value = previous
            assertTrue(root.deleteRecursively())
        }
    }

    private val source = ByteArray(4096 * 8) { byteArrayOf(0, 0, 0, 62, 0, 0, 0, -66)[it % 8] }

    @Test fun aLongTailSinceTheLastWaveformSnapshotSurvivesProcessDeath() = sandbox { ctx ->
        val rate = 96000
        val frames = rate * 31L + 1
        val first = Store.newTake(Config(rate = rate, channels = 2)).copy(
            frames = rate.toLong(), peaks = List(10) { .125f },
            marks = listOf(Mark(9, "Первый", "note")), gains = listOf(Gain(2, 1f))
        )
        Store.checkpoint(ctx, first)
        Store.openCapture(ctx, first).use { output ->
            repeat(rate / 4096) { output.write(source) }
            output.write(source, 0, rate % 4096 * 8)
            output.channel.position(94 + (frames - 1) * 8)
            output.write(byteArrayOf(0, 0, 0, 0, 0, 0, 64, -65)) // 0, -0.75
            output.fd.sync()
        }
        Store.recover(ctx)
        val recovered = Store.list(ctx).single { it.id == first.id }
        assertEquals(frames, recovered.frames)
        assertEquals(first.marks, recovered.marks)
        assertEquals(first.gains, recovered.gains)
        assertEquals(List(10) { .125f } + List(300) { 0f } + .75f, recovered.peaks)
    }

    @Test fun recoveredWaveformFollowsOnlyTheCompleteFramesOnDisk() = sandbox { ctx ->
        for (format in listOf("WAV32", "WAV24")) for (remembered in listOf(0, 5139, 17001)) {
            val take = Store.newTake(Config(channels = 2, format = format))
            val frames = 14303
            val samples = FloatArray(18000 * 2)
            samples[191] = .25f
            samples[4820 * 2 + 1] = -.375f
            samples[4800 * 2 + 1120] = .875f
            samples[(frames - 1) * 2 + 1] = -.75f
            samples[frames * 2] = 1f
            val checkpoint = CaptureSignal(take.config.rate, 2).apply { input(samples, remembered * 2) }
            Store.checkpoint(ctx, take.copy(frames = remembered.toLong(), peaks = checkpoint.overview()))
            Store.openCapture(ctx, take).use {
                val bytes = java.nio.ByteBuffer.allocate(samples.size * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                bytes.asFloatBuffer().put(samples)
                it.write(bytes.array(), 0, frames * 8 + 4)
            }
            Store.recover(ctx)
            val restored = Store.list(ctx).single { it.id == take.id }
            assertEquals(frames.toLong(), restored.frames)
            assertEquals(listOf(.25f, .875f, .75f), restored.peaks)
        }
    }

    @Test fun directWaveSurvivesTruncationAndReusesInode() = sandbox { ctx ->
        val take = Store.newTake(Config(channels = 2))
        Store.checkpoint(ctx, take)
        Store.openCapture(ctx, take).use {
            it.write(source)
            it.write(byteArrayOf(1, 2, 3))
        }
        val dir = Store.raw(ctx, take.id).parentFile!!
        val draft = File(dir, "capture.wav.incomplete")
        val inode = Os.stat(draft.absolutePath).st_ino
        assertFalse(Store.raw(ctx, take.id).exists())
        Store.recover(ctx)
        val restored = Store.list(ctx).single()
        assertEquals(4096L, restored.frames)
        val wav = File(Store.original(ctx, restored).path!!)
        assertFalse(draft.exists())
        assertEquals(inode, Os.stat(wav.absolutePath).st_ino)
        assertTrue(AudioFiles.verify(wav, "WAV32", 48000, 2, 4096L))
        val decoded = File(dir, "check.f32")
        AudioFiles.decode(wav, decoded)
        assertArrayEquals(source, decoded.readBytes())
        Store.recover(ctx)
        assertEquals(listOf(restored), Store.list(ctx))
    }

    @Test fun killedAfterAtomicMoveRecoversWithoutEncodingAgain() = sandbox { ctx ->
        val take = Store.newTake(Config(channels = 2)).copy(frames=4096L)
        val dir = Store.raw(ctx, take.id).parentFile!!
        Store.checkpoint(ctx, take)
        Store.openCapture(ctx, take).use { it.write(source) }
        val files = CaptureFiles(dir)
        files.finish(take) { Store.checkpoint(ctx, it) }
        val inode = Os.stat(files.audio(take).absolutePath).st_ino
        assertTrue(files.journal.isFile)
        assertTrue(Store.list(ctx).isEmpty())
        repeat(2) { Store.recover(ctx) }
        assertEquals(4096L, Store.list(ctx).single().frames)
        assertEquals(inode, Os.stat(files.audio(take).absolutePath).st_ino)
        assertFalse(files.journal.exists())
    }

    @Test fun repairCleansOnlyKnownPartsAndCommittedRaw() = sandbox { ctx ->
        for (committed in listOf(false, true)) {
            val take = Store.newTake(Config(format="WAV24", channels=2)).copy(frames=4096)
            val dir = Store.raw(ctx,take.id).parentFile!!
            val files = CaptureFiles(dir)
            files.raw.writeBytes(source)
            Store.checkpoint(ctx,take)
            AudioFiles.encode(files.raw,files.audio(take),"WAV24",48000,2)
            val inode = Os.stat(files.audio(take).absolutePath).st_ino
            val part = File(dir,"sona-12345.part").apply { writeBytes(ByteArray(4096)) }
            val other = File(dir,"user.part").apply { writeText("keep") }
            if (committed) File(dir, "take.json").writeText(take.json().toString())
            repeat(2) { Store.recover(ctx) }
            val saved = Store.list(ctx).single { it.id==take.id }
            assertEquals(Uri.fromFile(files.audio(take)), Store.original(ctx, saved))
            assertEquals(inode, Os.stat(files.audio(take).absolutePath).st_ino)
            assertFalse(files.raw.exists())
            assertFalse(part.exists())
            assertFalse(files.journal.exists())
            assertEquals("keep", other.readText())
        }
    }

    @Test fun neverDiscardSourceWhenReadyFileIsInvalid() = sandbox { ctx ->
        val take = Store.newTake(Config()).copy(frames=8192)
        val dir = Store.raw(ctx,take.id).parentFile!!
        val files = CaptureFiles(dir)
        files.raw.writeBytes(source)
        files.audio(take).writeBytes(ByteArray(100))
        File(dir,"take.json").writeText(take.json().toString())
        Store.checkpoint(ctx,take)
        Store.recover(ctx)
        assertArrayEquals(source, files.raw.readBytes())
        assertTrue(files.journal.exists())
    }

    @Test fun emptyDraftDoesNotBlockAnotherSession() = sandbox { ctx ->
        val take = Store.newTake(Config())
        Store.checkpoint(ctx, take)
        Store.openCapture(ctx,take).close()
        repeat(2){ Store.recover(ctx) }
        assertTrue(Store.list(ctx).isEmpty())
        assertFalse(CaptureFiles(Store.raw(ctx,take.id).parentFile!!).journal.exists())
    }
}
