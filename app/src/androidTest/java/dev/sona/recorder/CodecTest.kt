package dev.sona.recorder

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import org.junit.Assert.*
import org.junit.Test

class CodecTest {
    private val cache get() = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir

    @Test fun audioRoundTrip() {
        val work = File(cache, "codec-round-trip").apply { mkdirs() }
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
            raw.delete()
            decoded.delete()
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
