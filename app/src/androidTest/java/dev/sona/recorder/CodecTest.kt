package dev.sona.recorder

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class CodecTest {
    private val cache get() = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir

    @Test fun evenOnePartialFlacBlockRetainsEveryFrame() {
        val work = Files.createTempDirectory(cache.toPath(), "short-flac-").toFile()
        val raw = File(work, "in.pcm")
        val audio = File(work, "short.flac")
        val decoded = File(work, "roundtrip.pcm")
        try {
            for (channels in 1..2) for (frames in listOf(1234, 1, 16, 480, 4095, 4096, 4097, 8192)) {
                val data = ByteBuffer.allocate(frames * channels * 4).order(LITTLE_ENDIAN)
                if (frames != 1234) repeat(frames * channels) { i -> data.putFloat((i % 41 - 20) / 32f) }
                raw.writeBytes(data.array())
                try {
                    AudioFiles.encode(raw, audio, "FLAC", 48000, channels)
                    AudioFiles.decode(audio, decoded)
                    assertArrayEquals(data.array(), decoded.readBytes())
                } catch (e: Exception) {
                    throw AssertionError("channels=$channels, frames=$frames", e)
                } finally {
                    audio.delete()
                    decoded.delete()
                }
            }
        } finally {
            assertTrue(work.deleteRecursively())
        }
    }

    @Test fun losslessFlacDecodesToExactlyTheSamePcmAsWav24() {
        val work = Files.createTempDirectory(cache.toPath(), "quantization-").toFile()
        try {
            val raw = File(work, "test.f32")
            val decoded = File(work, "test-decoded.f32")
            val frames = 29149
            val edge = floatArrayOf(-2f, -1f, -8388607.5f / 8388608f, -.5f, 0f, .5f,
                8388607f / 8388608f, 1f, 2f)
            for (channels in 1..2) {
                val data = ByteBuffer.allocate(frames * channels * 4).order(LITTLE_ENDIAN)
                repeat(frames * channels) { i ->
                    val v = (i * 17009L % 16777216 - 8388608).toFloat()
                    data.putFloat(when {
                        i < edge.size -> edge[i]
                        i % 2 == 0 -> v / 8388608f
                        else -> (v + .5f) / 8388608f
                    })
                }
                raw.writeBytes(data.array())
                fun roundtrip(format: String): ByteArray {
                    val file = File(work, if (format == "FLAC") "test.flac" else "test.wav")
                    AudioFiles.encode(raw, file, format, 48000, channels)
                    assertTrue(AudioFiles.verify(file, format, 48000, channels, frames.toLong()))
                    AudioFiles.decode(file, decoded)
                    return decoded.readBytes()
                }
                assertArrayEquals("channels=$channels", roundtrip("WAV24"), roundtrip("FLAC"))
            }
        } finally {
            assertTrue(work.deleteRecursively())
        }
    }

    @Test fun audioRoundTrip() {
        val work = Files.createTempDirectory(cache.toPath(), "codec-round-trip-").toFile()
        val raw = File(work, "input.f32")
        val decoded = File(work, "decoded.f32")
        try {
            for (channels in 1..2) {
                val samples = FloatArray(17011 * channels) { i -> ((i * 73 % 30001) - 15000) / 16000f }
                val bytes = ByteBuffer.allocate(samples.size * 4).order(LITTLE_ENDIAN)
                bytes.asFloatBuffer().put(samples)
                raw.writeBytes(bytes.array())
                for (format in listOf("WAV32", "WAV24", "WAV16", "FLAC")) {
                    val file = File(work, if (format == "FLAC") "test.flac" else "test.wav")
                    AudioFiles.encode(raw, file, format, 48000, channels)
                    assertTrue(AudioFiles.verify(file, format, 48000, channels, 17011))
                    AudioFiles.decode(file, decoded)
                    val label = "$format × $channels"
                    assertEquals(label, raw.length(), decoded.length())
                    val result = FloatArray(samples.size)
                    ByteBuffer.wrap(decoded.readBytes()).order(LITTLE_ENDIAN).asFloatBuffer().get(result)
                    val tolerance = when (format) {
                        "WAV32" -> 0f
                        "WAV16" -> 1f / 32768
                        else -> 2f / 8388608
                    }
                    assertArrayEquals(label, samples, result, tolerance)
                    file.delete()
                }
            }
        } finally {
            assertTrue(work.deleteRecursively())
        }
    }

    @Test fun flacVerificationDecodesTheFinalBlockEvenWhenStreamInfoLooksCorrect() {
        val work = Files.createTempDirectory(cache.toPath(), "flac-truncation-").toFile()
        try {
            val raw = File(work, "input.f32")
            val flac = File(work, "test.flac")
            val decoded = File(work, "existing.f32").apply { writeText("old") }
            val frames = 17011
            val data = ByteBuffer.allocate(frames * 4).order(LITTLE_ENDIAN)
            repeat(frames) { i -> data.putFloat((i % 1024 - 512) / 1024f) }
            raw.writeBytes(data.array())
            AudioFiles.encode(raw, flac, "FLAC", 44100, 1)
            assertTrue(AudioFiles.verify(flac, "FLAC", 44100, 1, frames.toLong()))
            val bytes = flac.readBytes()
            val damaged = bytes.clone().apply { this[lastIndex] = (last().toInt() xor 1).toByte() }
            for (bad in listOf(bytes.copyOf(42), bytes.copyOf(bytes.size - 1), damaged)) {
                flac.writeBytes(bad)
                assertTrue(bad.inputStream().use { AudioFiles.matchesHeader(it, "FLAC", 44100, 1, frames.toLong()) })
                assertFalse(AudioFiles.verify(flac, "FLAC", 44100, 1, frames.toLong()))
                assertTrue(runCatching { AudioFiles.decode(flac, decoded) }.isFailure)
                assertEquals("old", decoded.readText())
                assertFalse(work.list().orEmpty().any { it.endsWith(".part") })
            }
        } finally {
            assertTrue(work.deleteRecursively())
        }
    }

    @Test fun resolveFiles() {
        val work = File(cache, "resolve-test").apply { mkdirs() }
        val raw = File(work, "input.f32")
        val audio = File(work, "SONA_test.wav")
        val marks = listOf(Mark(48000L, "Синхронизация", "sync"),
            Mark(201600L, "Удачный дубль", "good"), Mark(384000L, "Переснять", "redo"))
        val data = ByteBuffer.allocate(48000 * 10 * 4).order(LITTLE_ENDIAN)
        for (m in marks) data.putFloat(4 * m.frame.toInt(), 0.1f)
        try {
            raw.writeBytes(data.array())
            AudioFiles.encode(raw, audio, "WAV32", 48000, 1)
        } finally {
            raw.delete()
        }
        val (xml, edl) = Markers.export(audio, marks, 48000, 1, 480000L, 25.0, "01:00:00:00")
        val clip = xml.readText()
        val timeline = edl.readText()
        assertTrue(clip.contains(audio.name))
        for ((i, m) in marks.withIndex()) {
            assertTrue(clip.contains("<name>${m.label}</name><in>${m.frame / 1920}</in>"))
            assertTrue(timeline.contains("|M:${m.label} |D:1"))
            assertTrue(timeline.contains(listOf("01:00:01:00", "01:00:04:05", "01:00:08:00")[i]))
        }
    }
}
