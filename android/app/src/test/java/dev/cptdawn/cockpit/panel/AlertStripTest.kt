package dev.cptdawn.cockpit.panel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertStripTest {
    @Test
    fun pillsFillEachLineInOrderAndWrapWhenTheLineIsFull() {
        val pages = alertPages(listOf(100f, 100f, 100f, 50f), room = 250f, gap = 10f, lines = 2, marker = 60f)
        assertEquals(AlertPages(listOf(listOf(listOf(0, 1), listOf(2, 3)))), pages)
    }

    @Test
    fun pillsPastTheLastLineGoOnTheNextPageAndEachPageLeavesRoomForItsMarker() {
        // Two lines of two would hold four, but the last line of a page keeps 70 for the "1/2" marker.
        val pages = alertPages(List(6) { 100f }, room = 250f, gap = 10f, lines = 2, marker = 60f)
        assertEquals(AlertPages(listOf(listOf(listOf(0, 1), listOf(2)), listOf(listOf(3, 4), listOf(5)))), pages)
    }

    @Test
    fun aWidePillOnAPagesLastLineSitsAloneBesideTheMarker() {
        val pages = alertPages(listOf(100f, 100f, 240f, 50f, 50f), room = 250f, gap = 10f, lines = 2, marker = 60f)
        assertEquals(AlertPages(listOf(listOf(listOf(0, 1), listOf(2)), listOf(listOf(3, 4)))), pages)
    }

    @Test
    fun everyAlertShowsOnExactlyOnePageInOrderWhateverTheWidths() {
        val random = java.util.Random(7)
        repeat(200) {
            val widths = List(random.nextInt(30)) { 40f + random.nextInt(500) }
            val lines = 1 + random.nextInt(3)
            val pages = alertPages(widths, room = 404f, gap = 8f, lines = lines, marker = 52f).pages
            assertEquals(widths.indices.toList(), pages.flatten().flatten())
            assertTrue("no page has more than $lines lines", pages.all { it.size <= lines })
        }
    }

    @Test
    fun aPillWiderThanTheLineTakesALineOfItsOwn() {
        val pages = alertPages(listOf(400f, 50f), room = 250f, gap = 10f, lines = 3, marker = 60f)
        assertEquals(AlertPages(listOf(listOf(listOf(0), listOf(1)))), pages)
    }

    @Test
    fun noAlertsAreOneEmptyPage() {
        assertEquals(AlertPages(listOf(emptyList())), alertPages(emptyList(), room = 250f, gap = 10f, lines = 2, marker = 60f))
    }

    @Test
    fun pagesTakeTurnsOnTheHostsClock() {
        assertEquals(listOf(0, 0, 1, 1, 2, 0), listOf(0L, 7L, 8L, 15L, 16L, 24L).map { pageAt(pageTurn(it), 3) })
        assertEquals(0, pageAt(pageTurn(1_000_000L), 1))
        assertEquals(listOf(listOf(1, 2, 3, 4), listOf(5, 6, 7)), pagesOf((1..7).toList(), 5))
        assertEquals(listOf((1..5).toList()), pagesOf((1..5).toList(), 5))
    }

    @Test
    fun alertsShownWhenTheStripAppearsArriveQuietly() {
        val arrivals = Arrivals(listOf("cpu"))
        assertFalse(arrivals.arrive("cpu", now = 0.0))
        assertTrue(arrivals.arrive("gpu", now = 1.0))
        // A pill that comes back later arrives again.
        assertTrue(arrivals.arrive("cpu", now = 30.0))
    }

    @Test
    fun atMostFourAlertsSweepInWithinTenSeconds() {
        val arrivals = Arrivals(emptyList())
        val sweeps = (0 until 6).map { arrivals.arrive("a$it", now = it.toDouble()) }
        assertEquals(listOf(true, true, true, true, false, false), sweeps)
        // Ten seconds after the first, one sweep is free again.
        assertTrue(arrivals.arrive("late", now = 10.5))
        assertFalse(arrivals.arrive("later", now = 10.6))
    }
}
