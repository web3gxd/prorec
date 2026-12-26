package dev.sona.recorder

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.nio.file.Files
import java.util.zip.ZipFile
import kotlin.math.pow
import kotlin.random.Random
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ExportTest {
    @Test fun cancellationDuringFinalFlacVerificationLeavesSourceIntact() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(base.cacheDir.toPath(), "flac-cancel-").toFile()
        val ctx = object : ContextWrapper(base) {
            override fun getFilesDir() = File(root, "files")
            override fun getCacheDir() = File(root, "cache")
        }
        try {
            val take = Store.newTake(Config(format = "FLAC")).copy(frames = 300001)
            val raw = Store.raw(ctx, take.id).apply { writeBytes(ByteArray(take.frames.toInt() * 4)) }
            val file = File(raw.parentFile, take.basename + ".flac")
            AudioFiles.encode(raw, file, "FLAC", 48000, 1)
            val original = file.readBytes()
            for (mix in listOf(false, true)) {
                val stage = if (mix) "Проверяю файл" else "Проверяю исходник"
                val error = runCatching {
                    Store.export(ctx, take, processed = mix, resolve = !mix) { phase, done, total ->
                        if (stage == phase && done in 1 until total) throw java.util.concurrent.CancellationException()
                    }
                }.exceptionOrNull()
                assertTrue("$stage was not cancellable ($error)", error is java.util.concurrent.CancellationException)
                assertArrayEquals(original, file.readBytes())
                assertTrue(File(ctx.cacheDir, "share").list().isNullOrEmpty())
            }
        } finally {
            assertTrue(root.deleteRecursively())
        }
    }

    @Test fun wavSourceToFlac() = checkExport("WAV32", "FLAC")
    @Test fun flacSourceToWav() = checkExport("FLAC", "WAV32")

    private fun checkExport(sourceFormat: String, mixFormat: String) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(base.cacheDir.toPath(), "sona-export-test-").toFile()
        val ctx = object : ContextWrapper(base) {
            override fun getFilesDir() = File(root, "files")
            override fun getCacheDir() = File(root, "cache")
        }
        try {
            val config = Config(rate = 48000, channels = 2, format = sourceFormat,
                gain = 1f, recipe = factoryPresets.first { it.name == "Сцена" })
            val original = Take(
                "${System.nanoTime().toULong()}_${Random.nextInt(100000, 1000000)}",
                "Стерео тест", config, frames = 48013, offset = 2f,
                gains = listOf(Gain(12007, -5f), Gain(30001, 7f)),
                marks = listOf(Mark(1920, "Дубль", "good"), Mark(15360, "Перегруз", "auto"),
                    Mark(34560, "Финал", "note")),
                autos = listOf(Gain(15360, -3f)), peaks = listOf(.125f, .0625f)
            )
            val take = Take.parse(JSONObject(original.json().toString()))
            assertEquals(original, take)
            val raw = Store.raw(ctx, take.id)
            val source = File(raw.parentFile, "${take.basename}.${take.ext}")
            val data = ByteBuffer.allocate(take.frames.toInt() * 8).order(LITTLE_ENDIAN)
            repeat(take.frames.toInt()) { i ->
                val left = if (i % 2 == 0) .125f else -.125f
                data.putFloat(left).putFloat(-left / 2)
            }
            raw.writeBytes(data.array())
            AudioFiles.encode(raw, source, sourceFormat, 48000, 2)
            val saved = source.readBytes()
            raw.delete()

            val copy = Store.export(ctx, take, processed = false)
            assertArrayEquals(saved, copy.readBytes())
            val mix = Store.export(ctx, take, processed = true, fmt = mixFormat)
            assertEquals(if (mixFormat == "FLAC") "flac" else "wav", mix.extension)
            val decoded = File(root, "decoded.f32")
            AudioFiles.decode(mix, decoded)
            assertEquals(take.frames * 8, decoded.length())
            val output = ByteBuffer.wrap(decoded.readBytes()).order(LITTLE_ENDIAN)
            // The factory preset adds -6 dB, then these windows include each gain and the +2 dB edit.
            for ((frame, db) in listOf(6000 to -3, 22000 to -9, 40000 to 3)) {
                val scale = 10.0.pow(db / 20.0).toFloat()
                for (i in frame until frame + 128) {
                    for (ch in 0..1) {
                        val at = i * 8 + ch * 4
                        assertEquals("frame $i channel $ch", data.getFloat(at) * scale, output.getFloat(at), .000002f)
                    }
                }
            }
            for (auto in listOf(false, true)) {
                val zip = Store.export(ctx, take, processed = auto, resolve = true, fps = 25.0,
                    tc = "01:00:10:00", includeAuto = auto, fmt = mixFormat)
                val audio = if (auto) mix else copy
                ZipFile(zip).use { archive ->
                    fun bytes(name: String) = archive.getInputStream(checkNotNull(archive.getEntry(name))).use { it.readBytes() }
                    assertEquals(3, archive.size())
                    val xml = String(bytes(audio.nameWithoutExtension + ".xml"), Charsets.UTF_8)
                    val edl = String(bytes(audio.nameWithoutExtension + ".edl"), Charsets.UTF_8)
                    val payload = bytes(audio.name)
                    val crc = java.util.zip.CRC32().apply { update(payload) }.value
                    assertEquals(crc, archive.getEntry(audio.name).crc)
                    assertTrue(xml.contains("<!--prorec audio ${payload.size} ${crc.toString(16).padStart(8, '0')}-->"))
                    assertTrue(xml.contains("<name>${audio.name}</name>"))
                    assertTrue(xml.contains("<name>Дубль</name><in>1</in>"))
                    assertTrue(xml.contains("<name>Финал</name><in>18</in>"))
                    assertTrue(edl.contains("01:00:10:01") && edl.contains("01:00:10:18"))
                    assertTrue(edl.contains("|M:Дубль ") && edl.contains("|M:Финал "))
                    assertEquals(auto, xml.contains("Перегруз"))
                    assertEquals(auto, edl.contains("Перегруз"))
                    assertEquals(auto, edl.contains("01:00:10:08"))
                    if (auto) {
                        val unpacked = File(root, "mix.${audio.extension}").apply { writeBytes(bytes(audio.name)) }
                        AudioFiles.decode(unpacked, decoded)
                        assertArrayEquals(output.array(), decoded.readBytes())
                    } else assertArrayEquals(saved, bytes(audio.name))
                }
            }
            assertArrayEquals(saved, source.readBytes())
            assertEquals(original, Take.parse(JSONObject(take.json().toString())))
        } finally {
            assertTrue(root.deleteRecursively())
        }
    }
}
