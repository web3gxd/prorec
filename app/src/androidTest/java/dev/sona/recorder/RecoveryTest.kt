package dev.sona.recorder

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class RecoveryTest {
    @Test fun recoversCompleteStereoFramesAndMetadataExactlyOnce() {
        assertNull(Session.live.value)
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(base.cacheDir.toPath(), "sona-recovery-").toFile()
        val ctx = object : ContextWrapper(base) {
            override fun getFilesDir() = File(root, "files")
            override fun getCacheDir() = File(root, "cache")
        }
        val status = Session.status.value
        val revision = Session.revision.value
        try {
            val take = Store.newTake(Config(format = "WAV32", channels = 2, rate = 48000)).copy(
                title = "Тест восстановления", frames = 4096,
                marks = listOf(Mark(1920, "Дубль", "good"), Mark(4001, "Тишина", "auto")),
                gains = listOf(Gain(2500, -3f)), peaks = listOf(.25f, .5f)
            )
            Store.checkpoint(ctx, take)
            val raw = Store.raw(ctx, take.id)
            val journal = File(raw.parentFile, "pending.json")
            val frames = 4123
            val pcm = ByteBuffer.allocate(frames * 8).order(LITTLE_ENDIAN)
            repeat(frames) { i -> pcm.putFloat(i / 8192f).putFloat(-i / 16384f) }
            raw.outputStream().use {
                it.write(pcm.array())
                // Power loss partway through the right channel after the last checkpoint.
                it.write(byteArrayOf(1, 2, 3, 4, 5))
            }
            assertTrue(journal.isFile)
            assertTrue(Store.list(ctx).isEmpty())

            Store.recover(ctx)
            val recovered = Store.list(ctx).single()
            assertEquals(take.copy(title = take.title + " · восстановлено", frames = frames.toLong()), recovered)
            assertFalse(journal.exists())
            assertFalse(raw.exists())
            val audio = File(checkNotNull(Store.original(ctx, recovered).path))
            val decoded = File(root, "decoded.f32")
            AudioFiles.decode(audio, decoded)
            assertArrayEquals(pcm.array(), decoded.readBytes())

            val saved = audio.readBytes()
            val afterFirst = Session.revision.value
            Store.recover(ctx)
            assertEquals(listOf(recovered), Store.list(ctx))
            assertEquals(afterFirst, Session.revision.value)
            assertArrayEquals(saved, audio.readBytes())
        } finally {
            Session.revision.compareAndSet(revision + 1, revision)
            Session.status.compareAndSet("Сохранено · ${formats["WAV32"]}", status)
            assertTrue(root.deleteRecursively())
        }
    }
}
