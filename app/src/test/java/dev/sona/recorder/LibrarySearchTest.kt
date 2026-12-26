package dev.sona.recorder

import org.junit.Assert.*
import org.junit.Test

class LibrarySearchTest {
    private val later = Mark(129_600, "Второй хлопок", "sync")
    private val earlier = Mark(9_000, "Хлопок у камеры", "note")
    private val event = Mark(48_000, "Тишина", "auto")
    private val take = Take(
        id = "20261226_123456", title = "Съёмка на улице", config = Config(),
        frames = 144_000, marks = listOf(later, event, earlier)
    )

    @Test fun matchingAMarkerOpensTheEarliestHitEvenIfInputWasUnsorted() {
        val result = findTakes(listOf(take), "   ХЛОПОК ").single()
        assertEquals(earlier, result.marker)
        assertEquals(9_000L, result.startFrame)
        assertEquals(2, take.manualCount)
    }

    @Test fun titleAndEmptySearchBothStartAtZeroAndKeepLibraryOrder() {
        val second = take.copy(id = "20261226_134529", title = "Съемка у воды")
        for (q in listOf("съемка", "съёмка", "  ", "")) {
            val hits = findTakes(listOf(second, take), q)
            assertEquals(listOf(second, take), hits.map { it.take })
            assertTrue(hits.all { it.marker == null && it.startFrame == 0L })
        }
        assertTrue(findTakes(listOf(take), "пусто").isEmpty())
    }

    @Test fun automaticEventsCanBeFoundWithoutBecomingManualMarkers() {
        val automatic = take.copy(marks = listOf(event))
        assertEquals(0, automatic.manualCount)
        assertEquals(event, findTakes(listOf(automatic), "тишина").single().marker)
    }

    @Test fun lastFrameOfATakeDoesNotRewindToTheBeginning() {
        val end = Mark(take.frames, "Финал", "good")
        assertEquals(take.frames - 1, findTakes(listOf(take.copy(marks = listOf(end))), "финал").single().startFrame)
    }
}
