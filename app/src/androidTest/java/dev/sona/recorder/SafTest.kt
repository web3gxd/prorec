package dev.sona.recorder

import android.content.ContextWrapper
import android.net.Uri
import android.provider.DocumentsContract
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SafTest {
    @Test fun oldMetadataRetainsItsAudioNameAndPreset() {
        val take = Store.newTake(Config(recipe = factoryPresets[1])).copy(frames=1234L)
        val oldJson = take.json().apply { remove("legacyName"); remove("audioBytes") }
        val old = Take.parse(oldJson)
        assertEquals("SONA_" + old.id, old.basename)
        assertEquals(old.basename + ".sona.json", old.sideName)
        assertEquals(take.copy(legacyName = true), Take.parse(old.json()))
        assertEquals("prorec_" + take.id + ".prorec.json", take.sideName)
    }

    @Test fun externalSaveReimportAndUnavailableFolder() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(base.cacheDir, "sona-saf-${UUID.randomUUID()}")
        check(root.mkdir())
        fun sandbox(name: String) = object : ContextWrapper(base) {
            override fun getFilesDir() = File(root, "$name/files")
            override fun getCacheDir() = File(root, "$name/cache")
        }
        fun tree(id: String) = DocumentsContract.buildTreeDocumentUri("${base.packageName}.safdebug", id).toString()
        val startRevision = Session.revision.value
        val startStatus = Session.status.value
        try {
            val ctx = sandbox("writer")
            val path = tree(root.name)
            val take = Store.newTake(Config(format = "WAV32", folder = path, deviceId = 42)).copy(
                title = "Проверка папки", frames = 2049, marks = listOf(Mark(1200, "Дубль", "good")),
                gains = listOf(Gain(1000, -4f)), offset = 1.5f
            )
            val pcm = ByteBuffer.allocate(take.frames.toInt() * 4).order(LITTLE_ENDIAN)
            repeat(take.frames.toInt()) { pcm.putFloat(it / 4096f) }
            Store.raw(ctx, take.id).writeBytes(pcm.array())
            Store.finish(ctx, take)
            val written = Store.list(ctx).single()
            assertEquals("content", Store.original(ctx, written).scheme)
            assertEquals(Uri.parse(written.media), Store.original(ctx, written))
            val side = checkNotNull(ctx.contentResolver.openInputStream(Uri.parse(written.sidecar)))
                .bufferedReader().use { Take.parse(JSONObject(it.readText())) }
            // A capture.f32 migration produces a classic float WAV (58 bytes before the PCM).
            val expectedBytes = 58L + pcm.capacity()
            assertEquals(expectedBytes, File(root, take.basename + ".wav").length())
            assertEquals(expectedBytes, written.audioBytes)
            assertEquals(take.copy(config = take.config.copy(folder = "", deviceId = 0),
                audioBytes = expectedBytes), side)

            val fresh = sandbox("reader")
            assertEquals(1, Store.importFolder(fresh, path))
            assertEquals(0, Store.importFolder(fresh, path))
            val imported = Store.list(fresh).single()
            assertEquals(written.copy(config = take.config.copy(deviceId = 0)), imported)
            val decoded = File(root, "decoded.f32")
            AudioFiles.decode(Store.export(fresh, imported, processed = false), decoded)
            assertArrayEquals(pcm.array(), decoded.readBytes())

            val offline = sandbox("offline")
            val missing = take.copy(config = take.config.copy(folder = tree("sona-saf-${UUID.randomUUID()}")))
            Store.raw(offline, missing.id).writeBytes(pcm.array())
            Store.finish(offline, missing)
            val local = Store.list(offline).single()
            assertEquals(missing, local)
            assertEquals("file", Store.original(offline, local).scheme)
            AudioFiles.decode(Store.export(offline, local, processed = false), decoded)
            assertArrayEquals(pcm.array(), decoded.readBytes())
        } finally {
            Session.revision.compareAndSet(startRevision + 4, startRevision)
            Session.status.compareAndSet("Папка недоступна. Запись сохранена в prorec", startStatus)
            assertTrue(root.deleteRecursively())
        }
    }
}
