package dev.sona.recorder

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PcmReaderTest {
    @get:Rule val folder = TemporaryFolder()
    private val frames = 17011

    @Test fun wavRanges() {
        for (format in listOf("WAV16", "WAV24", "WAV32", "RIFF", "RF64")) {
            for (channels in 1..2) exercise(format, channels)
        }
    }

    @Test fun flacRanges() {
        for (channels in 1..2) exercise("FLAC", channels)
    }

    @Test fun cursorReachesBothSidesOfFourGiBAndTheLastFrameAfterThirteenHours() {
        // Sparse file: long offsets without allocating or writing gigabytes of silence.
        val rate = 48000
        val frames = 13L * 3600 * rate
        val file = folder.newFile("long.wav")
        val header = AudioFiles.waveCaptureHeader(rate, 1, frames)
        assertEquals("RF64", String(header, 0, 4))
        val boundary = (1L shl 32) / 4
        val positions = listOf(0L, boundary - 1, boundary, boundary + 1, Int.MAX_VALUE + 1L, frames - 1)
        RandomAccessFile(file, "rw").use { out ->
            out.write(header)
            positions.forEachIndexed { index, frame ->
                out.seek(header.size + frame * 4)
                out.write(ByteBuffer.allocate(4).order(LITTLE_ENDIAN).putFloat((index + 1) / 8f).array())
            }
            assertEquals(header.size + frames * 4, out.length())
        }
        assertTrue(AudioFiles.verify(file, "WAV32", rate, 1, frames))
        AudioFiles.openPcm(file, "WAV32", rate, 1, frames).use { reader ->
            val sample = FloatArray(1)
            for (index in positions.indices.reversed()) {
                reader.seek(positions[index])
                assertEquals(1, reader.read(sample))
                assertEquals((index + 1) / 8f, sample[0], 0f)
                if (positions[index] == frames - 1) assertEquals(0, reader.read(sample))
            }
        }
        RandomAccessFile(file, "rw").use { it.setLength(it.length() - 1) }
        assertFalse(AudioFiles.verify(file, "WAV32", rate, 1, frames))
    }

    private fun exercise(container: String, channels: Int) {
        val rng = Random(1977)
        // All generated samples are exactly representable in every tested format.
        val samples = FloatArray(frames * channels) { rng.nextInt(-30000, 30000) / 32768f }
        val data = ByteBuffer.allocate(samples.size * 4).order(LITTLE_ENDIAN)
        data.asFloatBuffer().put(samples)
        val file = folder.newFile("$container-$channels.bin")
        val format = when (container) {
            "RIFF", "RF64" -> {
                val bytes = AudioFiles.waveCaptureHeader(48000, channels, frames.toLong())
                if (container == "RF64") forceRf64(bytes, data.capacity())
                file.writeBytes(bytes + data.array())
                "WAV32"
            }
            else -> {
                val raw = folder.newFile("$container-$channels.raw").apply { writeBytes(data.array()) }
                AudioFiles.encode(raw, file, container, 48000, channels)
                container
            }
        }
        fun open() = AudioFiles.openPcm(file, format, 48000, channels, frames.toLong())
        val reader = open()
        reader.use {
            fun checkRange(start: Int, size: Int): Int {
                val buffer = FloatArray(size) { 2f }
                val count = minOf(size / channels, frames - start) * channels
                assertEquals(count, reader.read(buffer))
                val from = start * channels
                assertArrayEquals("$container × $channels at frame $start",
                    samples.copyOfRange(from, from + count), buffer.copyOf(count), 0f)
                if (count < size) assertEquals(2f, buffer[count], 0f)
                return start + count / channels
            }
            val positions = listOf(0, 1, 4095, 4096, 4097, frames - 1, frames, 0, 0, frames - 12) +
                List(25) { rng.nextInt(frames) }
            for (start in positions) {
                reader.seek(start.toLong())
                val next = checkRange(start, 511)
                checkRange(next, 9001)
            }
            reader.seek(0)
            var at = 0
            while (at < frames) at = checkRange(at, 1024)
            assertEquals(0, reader.read(FloatArray(10)))
            assertTrue(runCatching { reader.seek(frames + 1L) }.isFailure)
            assertTrue(runCatching { reader.seek(-1L) }.isFailure)
        }
        reader.close()
        assertTrue(runCatching { reader.read(FloatArray(2)) }.isFailure)
        assertTrue(runCatching { AudioFiles.openPcm(file, format, 44100, channels, frames.toLong()).close() }.isFailure)
        RandomAccessFile(file, "rw").use { it.setLength(it.length() - 3) }
        assertTrue(runCatching { open().use { it.read(FloatArray(samples.size)) } }.isFailure)
    }

    private fun forceRf64(header: ByteArray, payload: Int) {
        val size = payload.toLong()
        ByteBuffer.wrap(header).order(LITTLE_ENDIAN).apply {
            put("RF64".toByteArray()).putInt(-1)
            position(12)
            put("ds64".toByteArray()).putInt(28).putLong(size + 86).putLong(size).putLong(frames.toLong())
            putInt(90, -1)
        }
    }
}
