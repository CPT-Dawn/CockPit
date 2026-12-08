package dev.cptdawn.cockpit.panel

import org.junit.Assert.assertEquals
import org.junit.Test

/** The feed panel's row cache: it keeps the last rows it used and lets the oldest go. */
class RecentTest {
    @Test
    fun itKeepsAtMostItsLimitAndLetsTheRowUsedLongestAgoGo() {
        val recent = Recent<String, Int>(2)
        var made = 0
        fun lines(row: String) = recent.getOrPut(row) { ++made }

        assertEquals(1, lines("a"))
        assertEquals(2, lines("b"))
        // A row used again comes from the cache, and is now the newest.
        assertEquals(1, lines("a"))
        assertEquals(3, lines("c"))
        assertEquals(2, recent.size)
        // "b" was used longest ago, so it went; "a" stayed.
        assertEquals(1, lines("a"))
        assertEquals(4, lines("b"))
        assertEquals(4, made)
    }

    @Test
    fun aFeedPanelKeepsEveryRowAFeedShowsAtOnce() {
        val recent = Recent<Int, Int>(FIT_ROWS)
        repeat(10 * FIT_ROWS) { recent.getOrPut(it) { it } }
        assertEquals(FIT_ROWS, recent.size)
    }
}
