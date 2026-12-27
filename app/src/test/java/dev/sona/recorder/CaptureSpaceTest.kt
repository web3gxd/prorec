package dev.sona.recorder

import org.junit.Assert.*
import org.junit.Test

class CaptureSpaceTest {
    private val mono = Config(format = "WAV32")
    private val stereo = Config(rate = 96000, channels = 2, format = "FLAC")
    private val floor = 16L * 1024 * 1024

    @Test fun warningDependsOnRateAndChannelsAsWellAsFreeBytes() {
        val available = 160L * 1024 * 1024
        assertEquals(786L, CaptureSpace(mono, available).seconds)
        assertEquals(98L, CaptureSpace(stereo, available).seconds)
        assertNull(CaptureSpace(mono, available).warning)
        assertEquals("Мало места · меньше 2 мин", CaptureSpace(stereo, available).warning)
    }

    @Test fun existingSamplesReserveRoomForTheirConversionButNotForInPlaceFloat() {
        val frames = 48000L * 3600
        val available = floor + 48000 * 4L * 3610
        assertEquals(3610L, CaptureSpace(mono, available, frames).seconds)
        for (format in listOf("FLAC", "WAV16", "WAV24")) {
            assertEquals(5L, CaptureSpace(mono.copy(format = format), available, frames).seconds)
            assertEquals(0L, CaptureSpace(mono.copy(format = format), floor, frames).seconds)
        }
    }

    @Test fun theFinalizationReserveIsNotExtraTime() {
        assertFalse(CaptureSpace(mono, floor).canContinue)
        assertTrue(CaptureSpace(mono, floor + 1).canContinue)
        val frames = 96000L * 3600
        assertFalse(CaptureSpace(stereo, floor + frames * 8, frames).canContinue)
        assertTrue(CaptureSpace(stereo, floor + frames * 8 + 1, frames).canContinue)
    }

    @Test fun warningDoesNotCountDownEverySecondAndNeverPromisesExtraTime() {
        for (n in listOf(0L, 3L, 12L)) {
            assertEquals("Мало места · меньше 15 с", CaptureSpace(mono, floor + n * 192000).warning)
        }
        assertEquals("Мало места · меньше 30 с", CaptureSpace(mono, floor + 16 * 192000).warning)
        assertEquals("Мало места · меньше минуты", CaptureSpace(mono, floor + 47 * 192000).warning)
        assertEquals("Мало места · меньше 5 мин", CaptureSpace(mono, floor + 251 * 192000).warning)
    }
}
