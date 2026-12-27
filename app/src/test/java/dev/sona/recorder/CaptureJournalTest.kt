package dev.sona.recorder

import org.junit.Assert.*
import org.junit.Test

class CaptureJournalTest {
    private val t = Take("20261227_112233", "Тест", Config())

    @Test fun anHourOfUnchangedMetadataOnlyNeeds120WaveformCopies() {
        val schedule = CaptureJournal()
        var writes = 0
        for (ms in 0L until 3_600_000L step 3000L) {
            val current = t.copy(frames = 48 * ms, peaks = listOf(ms / 3_600_000f))
            if (schedule.needsSnapshot(current, ms)) writes++
        }
        assertEquals(120, writes)
    }

    @Test fun everyChangeIsDurableAtTheVeryNextSync() {
        val schedule = CaptureJournal()
        assertTrue(schedule.needsSnapshot(t, 0))
        val previous = t.copy(frames = 48000)
        for ((i, current) in listOf(
            previous.copy(marks = listOf(Mark(2, "Сцена", "note"))),
            previous.copy(gains = listOf(Gain(10, -3f))),
            previous.copy(autos = listOf(Gain(30, -1.5f))),
            previous.copy(input = "Встроенный"),
            previous.copy(info = "Вход · 48 кГц")
        ).withIndex()) {
            val now = 1000L + i * 900L
            assertTrue(schedule.needsSnapshot(current, now))
            assertFalse(schedule.needsSnapshot(current.copy(frames = 48100), now + 200))
            assertTrue(schedule.needsSnapshot(previous, now + 500))
        }
    }

    @Test fun explicitSavesAndNewSegmentsDoNotWaitForTheTimer() {
        val schedule = CaptureJournal()
        assertTrue(schedule.needsSnapshot(t, 1200))
        assertTrue(schedule.needsSnapshot(t, 2100, force = true))
        assertFalse(schedule.needsSnapshot(t.copy(frames = 1024), 32099))
        assertTrue(schedule.needsSnapshot(t, 32100))
    }
}
