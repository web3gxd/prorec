package dev.sona.recorder

import java.io.File
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AudioFilesTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun integerPcmHandlesHalfwayValuesSymmetricallyWithoutDcBias() {
        for (bits in listOf(16, 24)) {
            val scale = (1 shl (bits - 1)).toFloat()
            val input = floatArrayOf(-4.5f, -3.5f, -2.5f, -1.5f, -.5f, .5f, 1.5f, 2.5f, 3.5f, 4.5f)
            val raw = folder.newFile("half$bits.f32")
            val encoded = folder.newFile("half$bits.wav")
            val decoded = folder.newFile("decoded$bits.f32")
            val bytes = ByteBuffer.allocate(input.size * 4).order(LITTLE_ENDIAN)
            input.forEach { bytes.putFloat(it / scale) }
            raw.writeBytes(bytes.array())
            AudioFiles.encode(raw, encoded, "WAV$bits", 48000, 1)
            AudioFiles.decode(encoded, decoded)
            val pcm = ByteBuffer.wrap(decoded.readBytes()).order(LITTLE_ENDIAN)
            val actual = IntArray(input.size) { (pcm.float * scale).toInt() }
            assertArrayEquals(intArrayOf(-4,-4,-2,-2,0,0,2,2,4,4), actual)
            assertEquals(0, actual.sum())
        }
    }

    @Test fun wavFormatsPreservePrecisionLayoutAndOddPadding() {
        val source = folder.newFile("source.f32")
        val target = folder.newFile("output.wav")
        val decoded = folder.newFile("decoded.f32")
        for (channels in 1..2) {
            val samples = FloatArray(16385 * channels) { i -> ((i * 43 % 32771) - 16385) / 14000f }
            val bytes = ByteBuffer.allocate(samples.size * 4).order(LITTLE_ENDIAN)
            bytes.asFloatBuffer().put(samples)
            source.writeBytes(bytes.array())
            for (bits in listOf(16, 24, 32)) {
                var processed = 0
                AudioFiles.encode(source, target, "WAV$bits", 48000, channels) { data, n ->
                    assertEquals(0, n % channels)
                    for (i in 0 until n) data[i] = -data[i]
                    processed += n
                }
                assertEquals(samples.size, processed)
                val frames = (samples.size / channels).toLong()
                assertTrue(AudioFiles.verify(target, "WAV$bits", 48000, channels, frames))
                assertFalse(AudioFiles.verify(target, "WAV$bits", 44100, channels, frames))
                assertFalse(AudioFiles.verify(target, "WAV$bits", 48000, channels, frames + 1))
                assertFalse(AudioFiles.verify(target, "WAV$bits", 48000, 3 - channels, frames))
                val wav = ByteBuffer.wrap(target.readBytes()).order(LITTLE_ENDIAN)
                assertEquals(0, wav.capacity() % 2)
                assertEquals(wav.capacity() - 8, wav.getInt(4))
                assertEquals(channels, wav.getShort(22).toInt())
                assertEquals(48000, wav.getInt(24))
                assertEquals(bits, wav.getShort(34).toInt())
                assertEquals(samples.size * bits / 8, wav.getInt(if (bits == 32) 54 else 40))
                AudioFiles.decode(target, decoded)
                assertEquals(source.length(), decoded.length())
                val result = FloatArray(samples.size)
                ByteBuffer.wrap(decoded.readBytes()).order(LITTLE_ENDIAN).asFloatBuffer().get(result)
                val expected = FloatArray(samples.size) { i ->
                    if (bits == 32) -samples[i] else (-samples[i]).coerceIn(-1f, 1f)
                }
                assertArrayEquals(expected, result, if (bits == 32) 0f else 1f / (1 shl (bits - 1)))
            }
            AudioFiles.encode(source, target, "WAV32", 48000, channels)
            AudioFiles.decode(target, decoded)
            assertArrayEquals(source.readBytes(), decoded.readBytes())
        }
    }

    @Test fun directCaptureCrossesRiffLimitWithoutMovingTheSamples() {
        val lastRiff = (0xffffffffL - 86) / 8
        for (frames in listOf(0L, lastRiff, lastRiff + 1, 1L shl 29, (1L shl 32) + 1)) {
            val bytes = AudioFiles.waveCaptureHeader(96000, 2, frames)
            assertEquals(94, bytes.size)
            val header = ByteBuffer.wrap(bytes).order(LITTLE_ENDIAN)
            val rf64 = frames > lastRiff
            assertEquals(if (rf64) "RF64" else "RIFF", String(bytes, 0, 4))
            assertEquals(if (rf64) "ds64" else "JUNK", String(bytes, 12, 4))
            assertEquals("data", String(bytes, 86, 4))
            if (rf64) {
                assertEquals(-1, header.getInt(4))
                assertEquals(-1, header.getInt(90))
                assertEquals(frames * 8 + 86, header.getLong(20))
                assertEquals(frames * 8, header.getLong(28))
                assertEquals(frames, header.getLong(36))
            } else {
                assertEquals(frames * 8 + 86, header.getInt(4).toLong() and 0xffffffffL)
                assertEquals(frames * 8, header.getInt(90).toLong() and 0xffffffffL)
            }
            val pipe = object : ByteArrayInputStream(bytes + byteArrayOf(42)) {
                override fun skip(n: Long): Long = error("not seekable")
            }
            assertTrue(AudioFiles.matchesHeader(pipe, "WAV32", 96000, 2, frames))
            assertEquals(42, pipe.read())
        }
    }

    @Test fun directRiffAndRf64DecodeAndRejectTruncationOrWrongSampleCount() {
        val audio = folder.newFile("capture.wav")
        val raw = folder.newFile("decoded.f32")
        val pcm = ByteBuffer.allocate(16).order(LITTLE_ENDIAN).putFloat(1.25f).putFloat(-.5f)
            .putFloat(0f).putFloat(.125f).array()
        for (rf64 in listOf(false, true)) {
            val bytes = AudioFiles.waveCaptureHeader(48000, 2, 2)
            if (rf64) {
                ByteBuffer.wrap(bytes).order(LITTLE_ENDIAN).apply {
                    put("RF64".toByteArray()).putInt(-1)
                    position(12)
                    put("ds64".toByteArray()).putInt(28).putLong(102).putLong(16).putLong(2)
                    putInt(90, -1)
                }
            }
            audio.writeBytes(bytes + pcm)
            assertTrue(AudioFiles.verify(audio, "WAV32", 48000, 2, 2))
            AudioFiles.decode(audio, raw)
            assertArrayEquals(pcm, raw.readBytes())
            audio.writeBytes(bytes + pcm.copyOf(15))
            assertFalse(AudioFiles.verify(audio, "WAV32", 48000, 2, 2))
            assertThrows(IllegalArgumentException::class.java) { AudioFiles.decode(audio, raw) }
            assertArrayEquals(pcm, raw.readBytes())
            bytes[82] = 3 // fact frame count
            assertFalse(AudioFiles.matchesHeader(bytes.inputStream(), "WAV32", 48000, 2, 2))
        }
    }

    @Test fun flacHeaderPreservesAll36SampleCountBits() {
        val frames = (1L shl 35) + 13
        val info = (48000L shl 44) or (1L shl 41) or (23L shl 36) or frames
        val bytes = ByteBuffer.allocate(42).putInt(0x664c6143).putInt(34)
            .putShort(4096).putShort(4096).putLong(18, info).array()
        assertTrue(AudioFiles.matchesHeader(bytes.inputStream(), "FLAC", 48000, 2, frames))
        assertFalse(AudioFiles.matchesHeader(bytes.inputStream(), "FLAC", 48000, 2, 13))
        assertFalse(AudioFiles.matchesHeader(bytes.copyOf(41).inputStream(), "FLAC", 48000, 2, frames))
        assertFalse(AudioFiles.matchesHeader(bytes.inputStream(), "FLAC", 48000, 1, frames))
        assertFalse(AudioFiles.matchesHeader(bytes.inputStream(), "WAV24", 48000, 2, frames))
    }

    @Test fun failedProcessingAndTruncatedInputLeaveDestinationIntact() {
        val source = folder.newFile("input.f32").apply { writeBytes(ByteArray(32)) }
        val target = folder.newFile("saved.wav").apply { writeText("old") }
        assertThrows(IllegalStateException::class.java) {
            AudioFiles.encode(source, target, "WAV24", 48000, 2) { _, _ -> error("failed") }
        }
        assertEquals("old", target.readText())
        source.appendBytes(byteArrayOf(1))
        assertThrows(IllegalArgumentException::class.java) {
            AudioFiles.encode(source, target, "WAV32", 48000, 2)
        }
        assertEquals("old", target.readText())
    }

    @Test fun xmlUsesClipPositionsAndEdlUsesTimelineOffset() {
        val audio = folder.newFile("Тест & A.wav")
        val marks = listOf(Mark(201600, "Дубль <А> & Б", "good"), Mark(201601, "Заметка", "note"))
        val (xml, edl) = Markers.export(audio, marks, 48000, 2, 480000, 25.0, "01:00:10:00")
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml)
        assertEquals(1, doc.getElementsByTagName("marker").length)
        val mark = doc.getElementsByTagName("marker").item(0)
        assertEquals("Дубль <А> & Б / Заметка", mark.firstChild.textContent)
        assertEquals("105", mark.firstChild.nextSibling.textContent)
        assertTrue(edl.readText().contains("01:00:14:05 01:00:14:06"))
    }

    @Test fun fractionalFrameRatesUseExactTimebaseAndDropFrameBoundaries() {
        val audio = folder.newFile("drop.wav")
        val marks = listOf(Mark(0, "Старт", "sync"), Mark(48048L * 600, "Конец", "note"))
        val (xml, edl) = Markers.export(audio, marks, 48000, 1, 48000L * 604, 29.97, "00:00:59;29")
        assertTrue(xml.readText().contains("<in>18000</in>"))
        assertTrue(edl.readText().contains("00:00:59;29 00:01:00;02"))
        assertTrue(edl.readText().contains("00:11:00;19"))
        assertThrows(IllegalArgumentException::class.java) {
            Markers.export(audio, marks, 48000, 1, 480000, 29.97, "00:01:00;01")
        }
    }
}
