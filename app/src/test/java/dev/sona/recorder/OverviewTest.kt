package dev.sona.recorder

import org.junit.Assert.*
import org.junit.Test

class OverviewTest {
    @Test fun oneMillisecondTailDoesNotFillHalfOfShortTake() {
        val columns = PeakColumns(listOf(.1f, 1f), 4848, 48000, 50)
        assertEquals(.1f, columns.peak(0), 0f)
        assertEquals(.1f, columns.peak(48), 0f)
        assertEquals(1f, columns.peak(49), 0f)
    }

    @Test fun includesPeaksExactlyOnEitherSideOfTheBoundary() {
        val columns = PeakColumns(listOf(.9f, .4f, .2f, .8f), 17640, 44100, 2)
        assertEquals(.9f, columns.peak(0), 0f)
        assertEquals(.8f, columns.peak(1), 0f)
        assertEquals(0f, PeakColumns(emptyList(), 44100, 44100, 2).peak(1), 0f)
        // Legacy waveforms may have a different interval. They still span the whole take.
        assertEquals(.52f, PeakColumns(listOf(.24f, .52f), 9, 48000, 2).peak(1), 0f)
    }

    @Test fun overviewAfterResumeMatchesUninterruptedCaptureAtEveryCompressionBoundary() {
        val rate = 1000
        val frames = 2048 * 200 + 1
        val pcm = FloatArray(frames) { ((it % 231) - 115) / 160f }
        for (then in listOf(0, 1, 200, 204799, 204800, 205000, 409599, 409600)) {
            val current = CaptureSignal(rate, 1)
            current.input(pcm, then)
            for (end in listOf(105, 204799, frames)) {
                val expected = CaptureSignal(rate, 1)
                expected.input(pcm, end)
                val restored = CaptureSignal(rate, 1)
                assertTrue(restored.seedOverview(then.toLong(), current.overview(), end.toLong()))
                val start = restored.frames.toInt()
                if (then <= end) assertTrue(then - start < overviewSpan(rate, then.toLong()))
                restored.input(pcm.copyOfRange(start, end), end - start)
                assertEquals(end.toLong(), restored.frames)
                assertEquals("checkpoint=$then end=$end", expected.overview(), restored.overview())
            }
        }
    }

    @Test fun incompatibleLegacySnapshotsAreLeftIntact() {
        val signal = CaptureSignal(48000, 2)
        assertFalse(signal.seedOverview(4096, listOf(.25f, .5f), 4181))
        assertEquals(0L, signal.frames)
    }
}
