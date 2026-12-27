package dev.sona.recorder

import org.junit.Assert.*
import org.junit.Test

class ExportSizeTest {
    private val t = Take("20261227_210000_000_123456", "Беседа", Config(), frames = 1001L)

    @Test fun anOddNumberOf24bitSamplesNeedsPadding() {
        assertEquals(3048L, t.estimatedAudioBytes(true, "WAV24"))
        assertEquals(2046L, t.estimatedAudioBytes(true, "WAV16"))
        assertEquals(4062L, t.estimatedAudioBytes(true, "WAV32"))
    }

    @Test fun stereoOverFourGiBIncludesTheRf64Header() {
        val long = t.copy(config = t.config.copy(channels = 2), frames = 536870912L)
        assertEquals(4294967296L + 94, long.estimatedAudioBytes(true, "WAV32"))
        assertEquals(3221225472L + 44, long.estimatedAudioBytes(true, "WAV24"))
    }

    @Test fun aCompressedSizeIsOnlyKnownAfterEncoding() {
        val flac = t.copy(config = t.config.copy(format = "FLAC"))
        assertNull(flac.estimatedAudioBytes(false, "WAV32"))
        assertEquals(934L, flac.copy(audioBytes = 934).estimatedAudioBytes(false, "WAV24"))
        assertNull(flac.copy(audioBytes = 934).estimatedAudioBytes(true, "FLAC"))
        assertEquals(3048L, flac.copy(audioBytes = 934).estimatedAudioBytes(true, "WAV24"))
    }

    @Test fun sizeFitsTheRussianRecordingInterface() {
        assertEquals("16 КБ", displayBytes(16000))
        assertEquals("2,1 МБ", displayBytes(2100000))
        assertEquals("4,3 ГБ", displayBytes(4294967390))
    }
}
