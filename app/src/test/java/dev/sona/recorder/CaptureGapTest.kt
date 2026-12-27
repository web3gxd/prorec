package dev.sona.recorder

import org.junit.Assert.*
import org.junit.Test

class CaptureGapTest {
    private val times = listOf(0L, 1000, 1800, 2100, 2350, 2600, 3000, 3500, 4000, 4300, 5000)

    private fun trace(afterDelay: Long, rate: Int = 48000): List<CaptureClock.Gap> {
        val c = CaptureClock(rate)
        return times.mapNotNull { ms ->
            val lag = when {
                ms < 1800 -> 0L
                ms < 2350 -> 431L
                else -> afterDelay
            }
            c.observe(ms, (ms - lag) * rate / 1000)
        }
    }

    @Test fun delayedBatchThatCatchesUpAfterTwoEmptyReadsDoesNotLeaveAMarker() {
        for (rate in listOf(44100, 48000, 96000)) assertTrue(trace(0, rate).isEmpty())
    }

    @Test fun aPersistentLossKeepsTheEarliestFrame() {
        assertEquals(listOf(CaptureClock.Gap(1369 * 48L, 431L)), trace(431L))
    }

    @Test fun aLateBatchCanMakeTheLossSmallerWithoutHidingIt() {
        assertEquals(listOf(CaptureClock.Gap(1369 * 48L, 305L)), trace(305L))
    }

    @Test fun aMultiSecondQueueGetsTimeToDrainButCannotHidePermanentLoss() {
        for (catchesUp in listOf(true, false)) {
            val c = CaptureClock(48000)
            c.observe(0, 0)
            val reports = (5400L..16500L step 300).mapNotNull { ms ->
                val lag = if (catchesUp && ms >= 9300) 0L else 4328L
                c.observe(ms, (ms - lag) * 48)
            }
            if (catchesUp) assertTrue(reports.isEmpty())
            else assertEquals(listOf(CaptureClock.Gap(1072 * 48L, 4328L)), reports)
        }
    }

    @Test fun aShortTakeCannotSilentlyDropAWarningThatIsBeingChecked() {
        val c = CaptureClock(48000)
        c.observe(0, 0)
        c.observe(1800, 1369 * 48L)
        c.observe(2100, 1669 * 48L)
        assertEquals(CaptureClock.Gap(1369 * 48L, 431L), c.finish())
        assertNull(c.finish())
    }

    @Test fun finalDrainCanStillResolveAFalseAlarmBeforePauseOrStop() {
        for (lag in listOf(0L, 300L, 431L)) {
            val c = CaptureClock(48000)
            c.observe(0, 0)
            c.observe(1800, 1369 * 48L)
            c.observe(2100, 1669 * 48L)
            val gap = c.finish(2350, (2350L - lag) * 48)
            if (lag == 0L) assertNull(gap) else assertEquals(CaptureClock.Gap(1369 * 48L, lag), gap)
            assertNull(c.finish())
        }
    }

    @Test fun pauseDoesNotLeakItsClockIntoTheNextSegment() {
        val c = CaptureClock(48000)
        c.observe(0, 0)
        c.observe(1800, 1369 * 48L)
        c.observe(2100, 1669 * 48L)
        c.finish()
        c.reset(1669 * 48L)
        for (i in 1..50) {
            assertNull(c.observe(90000 + i * 251L, 1669 * 48L + i * 12000L))
        }
        assertNull(c.finish())
    }
}
