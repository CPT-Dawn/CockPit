package dev.cptdawn.cockpit.stage

import dev.cptdawn.cockpit.History
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The points a chart draws a series from: every peak kept, no stray ticks, and the newest sample left to the live head. */
class TraceTest {
    private val start = Instant.parse("2026-12-06T18:00:00Z")

    private fun history(vararg samples: Pair<Long, Double?>) = History().apply { for ((second, value) in samples) add(start.plusSeconds(second), value) }

    private fun trace(history: History, width: Float = 1_280f) = Trace(width, windowSeconds = 300f).apply { update(history) }

    @Test
    fun aWideChartHasAPointForEverySampleOfItsWindow() {
        val trace = trace(history(*Array(301) { it.toLong() to (it % 7).toDouble() }))
        // One sample a second: 301 in the window, the newest of which the head draws.
        assertEquals(300, trace.size)
        assertEquals("they span the whole chart", -1_280f * 299 / 300, trace.x[0], .5f)
    }

    @Test
    fun theNewestSampleIsLeftToTheLiveHeadSoTheLineNeverRunsAheadOfIt() {
        val trace = trace(history(0L to 2.0, 1L to 4.0, 2L to 10.0))
        assertEquals(start.plusSeconds(1).toEpochMilli(), trace.anchor)
        assertEquals(2, trace.size)
        assertEquals(4f, trace.value[1], 1e-3f)
        assertEquals(0f, trace.x[1], 1e-3f)
    }

    @Test
    fun theLastPointIsItsSampleExactlyWhereTheHeadSettledOnIt() {
        // A narrow chart: one point stands for over two seconds, and the two older samples share it.
        val trace = trace(history(0L to 9.0, 1L to 2.0, 2L to 5.0), width = 200f)
        // The bucket's peak would put the head's old resting place at 9; the line ends at 2, where it rested.
        assertEquals(2f, trace.value[trace.size - 1], 1e-3f)
    }

    @Test
    fun aPeakTheHeadNeverReachedStaysInTheLineWhenTheNextSnapshotCameEarly() {
        // The Snapshot at 5 s came while the head had only eased part-way to the 8 at 4 s.
        val trace = trace(history(0L to 2.0, 2L to 4.0, 4L to 8.0, 5L to 1.0), width = 200f)
        assertEquals(start.plusSeconds(4).toEpochMilli(), trace.anchor)
        assertEquals(8f, trace.value[trace.size - 1], 1e-3f)
    }

    @Test
    fun samplesTooShortForALineDrawNone() {
        assertFalse("one sample", trace(history(0L to 5.0), width = 120f).drawn)
        assertFalse("two samples two seconds apart", trace(history(0L to 5.0, 2L to 6.0), width = 120f).drawn)
        val gap = Array<Pair<Long, Double?>>(30) { it * 2L to null }
        assertFalse("two samples after a minute of gap", trace(history(*gap, 60L to 5.0, 62L to 6.0), width = 120f).drawn)
        assertFalse("short runs across a gap", trace(history(-2L to 5.0, *gap, 60L to 5.0, 62L to 6.0), width = 120f).drawn)
    }

    @Test
    fun twoMinutesOfSamplesDrawTheirLine() {
        assertTrue(trace(history(*Array(60) { it * 2L to 50.0 + it }), width = 120f).drawn)
    }

    @Test
    fun aMissingSampleLeavesAGap() {
        val trace = trace(history(0L to 1.0, 10L to 2.0, 20L to null, 30L to 3.0, 40L to 4.0))
        assertEquals(listOf(false, false, true, false), List(trace.size) { trace.value[it].isNaN() })
    }

    @Test
    fun theHazeRunsFromTheLeastToTheMostOfTheCores() {
        val cores = listOf(history(0L to .1, 30L to .8, 60L to .4), history(0L to .5, 30L to .2, 60L to .6), history(0L to .3, 30L to .3, 60L to null))
        val most = Trace(1_280f, 300f).apply { envelope(cores, largest = true) }
        val least = Trace(1_280f, 300f).apply { envelope(cores, largest = false) }
        assertEquals(listOf(.5f, .8f, .6f), List(most.size) { most.value[it] })
        assertEquals(listOf(.1f, .2f, .4f), List(least.size) { least.value[it] })
    }

    @Test
    fun theHeadWalksFromTheLastPointToTheNewestSampleOverTheGap() {
        fun at(now: Double) = headMillis(kept = 10_000L, newest = 12_000L, now = now, cadenceSeconds = 2f)
        assertEquals(10_000.0, at(12_000.0), 1e-6)
        assertEquals(11_000.0, at(13_000.0), 1e-6)
        assertEquals(12_000.0, at(14_000.0), 1e-6)
        assertEquals("then it rests on the newest sample", 12_000.0, at(15_500.0), 1e-6)
    }
}
