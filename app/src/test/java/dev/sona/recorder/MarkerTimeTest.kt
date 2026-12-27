package dev.sona.recorder

import org.junit.Assert.*
import org.junit.Test

class MarkerTimeTest {
    @Test fun changingTheLabelNeverRoundsAPositionToMillis() {
        for (rate in listOf(44100, 48000, 96000)) {
            val end = 7L * 3600 * rate + 301
            for (at in listOf(0L, 1L, 31L, 43910L, end - 1, end)) {
                val fields = markerFields(at, rate)
                assertEquals(at, markerPosition(fields, at, rate, end))
                assertEquals(at, markerPosition(fields.map { it.toLong().toString() }, at, rate, end))
            }
        }
    }

    @Test fun manualEntryUsesTheFirstFrameWithinTheChosenMillisecond() {
        for (rate in listOf(44100, 48000, 96000)) {
            val end = 109L * 3600 * rate
            for (ms in listOf(1L, 999L, 60237L, 362219879L)) {
                val expected = (ms * rate + 999) / 1000
                val fields = markerFields(expected, rate)
                assertEquals(expected, markerPosition(fields, 0, rate, end))
                assertEquals(ms, expected * 1000 / rate)
                assertTrue((expected - 1) * 1000 / rate < ms)
            }
        }
    }

    @Test fun invalidFieldsNeverWrapOrChangeTheClip() {
        val rate = 48000
        val last = 6500L * 48
        fun parse(vararg parts: String) = markerPosition(parts.toList(), 50L, rate, last)
        assertEquals(last, parse("00", "00", "06", "500"))
        assertNull(parse("00", "00", "06", "501"))
        assertNull(parse("", "0", "0", "2"))
        assertNull(parse("00", "00", "-1", "3"))
        assertNull(parse("00", "00", "5", "1000"))
        assertNull(parse("0", "1", "2"))
        assertNull(parse("99999999999999999", "00", "00", "000"))
        for (pair in listOf("60" to "00", "00" to "60")) {
            assertNull(markerPosition(listOf("00", pair.first, pair.second, "000"), 0, 48000, 172800000L))
        }
    }

    @Test fun aNudgeKeepsTheOriginalSamplePhaseAndStopsAtTheEdges() {
        val rate = 44100
        val end = rate * 5L
        assertEquals(4473L, nudgeMarker(63L, 1, rate, end))
        assertEquals(63L, nudgeMarker(4473L, -1, rate, end))
        assertEquals(0L, nudgeMarker(25L, -1, rate, end))
        assertEquals(end, nudgeMarker(end - 1, 1, rate, end))
    }
}
