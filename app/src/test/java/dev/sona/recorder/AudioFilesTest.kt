package dev.sona.recorder

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AudioFilesTest {
    @get:Rule val folder = TemporaryFolder()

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
