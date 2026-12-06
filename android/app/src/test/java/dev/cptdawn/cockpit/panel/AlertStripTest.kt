package dev.cptdawn.cockpit.panel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertStripTest {
    private val more = { _: Int -> 60f }

    @Test
    fun pillsFillEachLineInOrderAndWrapWhenTheLineIsFull() {
        val lines = alertLines(listOf(100f, 100f, 100f, 50f), room = 250f, gap = 10f, lines = 2, more = more)
        assertEquals(AlertLines(listOf(listOf(0, 1), listOf(2, 3)), more = 0), lines)
    }

    @Test
    fun pillsPastTheLastLineAreCountedInAMoreThatFitsBesideThem() {
        // Two lines of two hold four; the last line gives a pill up to make room for "+3 more".
        val lines = alertLines(List(6) { 100f }, room = 250f, gap = 10f, lines = 2, more = more)
        assertEquals(AlertLines(listOf(listOf(0, 1), listOf(2)), more = 3), lines)
    }

    @Test
    fun aWidePillOnTheLastLineMakesWayForTheMoreSoNothingHidesUncounted() {
        // The third pill fills the last line alone; it gives way to "+3 more".
        val lines = alertLines(listOf(100f, 100f, 240f, 50f, 50f), room = 250f, gap = 10f, lines = 2, more = more)
        assertEquals(AlertLines(listOf(listOf(0, 1), emptyList()), more = 3), lines)
    }

    @Test
    fun aPillWiderThanTheLineTakesALineOfItsOwn() {
        val lines = alertLines(listOf(400f, 50f), room = 250f, gap = 10f, lines = 3, more = more)
        assertEquals(AlertLines(listOf(listOf(0), listOf(1)), more = 0), lines)
    }

    @Test
    fun noAlertsAreNoLines() {
        assertEquals(AlertLines(emptyList(), more = 0), alertLines(emptyList(), room = 250f, gap = 10f, lines = 2, more = more))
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
