package dev.sona.recorder

import org.junit.Assert.*
import org.junit.Test

class MarkerRowsTest {
    private val automatic = Mark(400L, "Пик на входе", "auto")
    private val manual = Mark(400L, "Сцена 2", "good")
    private val marks = listOf(automatic, manual, automatic, manual, Mark(800, "Синхронизация", "sync"))

    @Test fun filteringNeverLosesTheOriginalIndexOfAnIdenticalLabel() {
        val mine = MarkerRows(marks, MarkerGroup.MINE)
        assertTrue(mine.mixed)
        assertEquals(listOf(manual, manual, marks[4]), mine.points)
        assertEquals(listOf(1, 3, 4), mine.points.indices.map(mine::sourceIndex))
        val auto = MarkerRows(marks, MarkerGroup.AUTO)
        assertEquals(listOf(0, 2), auto.points.indices.map(auto::sourceIndex))
        val all = MarkerRows(marks, MarkerGroup.ALL)
        assertSame(marks, all.points)
        assertEquals(5, marks.size)
    }

    @Test fun removingTheLastVisibleMarkerCannotHideTheOppositeGroup() {
        for (list in listOf(emptyList(), listOf(automatic), listOf(manual))) {
            for (choice in MarkerGroup.entries) {
                val rows = MarkerRows(list, choice)
                assertFalse(rows.mixed)
                assertSame(list, rows.points)
            }
        }
    }
}
