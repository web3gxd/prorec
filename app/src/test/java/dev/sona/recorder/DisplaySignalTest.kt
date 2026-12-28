package dev.sona.recorder

import org.junit.Assert.*
import org.junit.Test

class DisplaySignalTest {
    @Test fun liveWaveHasAThinFloorAndKeepsPeaks() {
        assertEquals(0f, waveHeight(.001f), 0f)
        assertTrue(waveHeight(.01f) in .06f.. .08f)
        assertTrue(waveHeight(.25f) in .45f.. .5f)
        assertEquals(1f, waveHeight(1f), .00001f)
    }

    @Test fun peakExpiresRelativeToItsOwnTimestamp() {
        val hold = PeakHold()
        assertEquals(-64f, hold.update(0, -64f), 0f)
        assertEquals(-.02f, hold.update(799, -.02f), 0f)
        assertEquals(-.02f, hold.update(801, -9f), 0f)
        assertEquals(-.02f, hold.update(1598, -24f), 0f)
        assertEquals(-9f, hold.update(1599, -72f), 0f)
        assertEquals(-24f, hold.update(1601, -70f), 0f)
        assertEquals(-70f, hold.update(2400, -72f), 0f)
        assertEquals(-80f, hold.update(20, -80f), 0f)
    }

    @Test fun repeatedPlateauRefreshesHoldAndSilenceNeverLightsTheFirstBar() {
        val hold = PeakHold()
        repeat(3000) { assertEquals(-3f, hold.update(it.toLong(), -3f), 0f) }
        assertEquals(-3f, hold.update(3798, -100f), 0f)
        assertEquals(-100f, hold.update(3799, Float.NaN), 0f)
        assertEquals(-1, segmentIndex(-60.01f))
        assertEquals(-1, segmentIndex(Float.NaN))
        assertEquals(0, segmentIndex(-60f))
        assertEquals(32, segmentIndex(-12f))
        assertEquals(38, segmentIndex(-3f))
        assertEquals(39, segmentIndex(2f))
    }

    @Test fun markerUsesColumnBoundariesThroughPartialReadsAndAfterHours() {
        for (rate in listOf(44100, 48000, 96000)) {
            val edge = 13L * 3600 * rate
            val span = rate / 25
            assertEquals(1f, liveMarkFraction(edge, edge, rate, 100), 0f)
            assertEquals(.99f, liveMarkFraction(edge, edge + 1, rate, 100), 1e-6f)
            assertEquals(.99f, liveMarkFraction(edge, edge + span, rate, 100), 1e-6f)
            assertEquals(.995f, liveMarkFraction(edge + span/2, edge + span, rate, 100), 1e-6f)
            assertEquals(0f, liveMarkFraction(edge - span * 100, edge, rate, 100), 1e-6f)
            assertTrue(liveMarkFraction(0, edge, rate, 100) < 0f)
        }
    }
}
