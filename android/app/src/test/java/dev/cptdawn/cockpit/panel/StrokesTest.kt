package dev.cptdawn.cockpit.panel

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import dev.cptdawn.cockpit.History
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The stroke batches the instruments draw with keep every stroke they are given, however many. */
@RunWith(RobolectricTestRunner::class)
class StrokesTest {
    @Test
    fun aBatchHoldsEveryLineItIsGiven() {
        val batch = LineBatch(groups = 2, capacity = 4)
        repeat(96) { batch.add(0, Color.White, Offset(0f, 0f), Offset(1f, 1f)) }
        batch.add(1, Color.White, Offset(0f, 0f), Offset(1f, 1f))
        assertEquals(96, batch.lines(0))
        assertEquals(1, batch.lines(1))
    }

    @Test
    fun aWideGraphDrawsASegmentForEveryBucketOfItsWindow() {
        val start = Instant.parse("2026-12-06T18:00:00Z")
        val history = History()
        for (second in 0L..600L) history.add(start.plusSeconds(second), (second % 7).toDouble())
        // Full width at one sample a second: 600 one-second buckets before the newest, which the
        // head draws, and 599 segments between them.
        val trace = Trace(w = 1_280f, h = 100f, windowSeconds = 600f, stroke = 1f)
        trace.update(history, generation = 1, floor = 0f, top = 10f, color = Color.White, fill = null)
        assertEquals(599, trace.segments)
    }

    @Test
    fun theNewestSampleIsLeftToTheLiveHeadSoTheLineNeverRunsAheadOfIt() {
        val start = Instant.parse("2026-12-06T18:00:00Z")
        val history = History()
        history.add(start, 2.0)
        history.add(start.plusSeconds(1), 4.0)
        history.add(start.plusSeconds(2), 10.0)
        val trace = Trace(w = 1_280f, h = 100f, windowSeconds = 600f, stroke = 1f)
        trace.update(history, generation = 1, floor = 0f, top = 10f, color = Color.White, fill = null)
        // The kept picture ends at the sample before the newest, 4 on a 0 to 10 scale; the head
        // glides on from there to the newest, so the line grows with it instead of jumping ahead.
        assertEquals(start.plusSeconds(1).toEpochMilli(), trace.anchor)
        assertEquals(60f, trace.lastY, 1e-3f)
        assertEquals(1, trace.segments)
    }

    @Test
    fun thePicturesLastPointIsItsSampleExactlyWhereTheHeadSettledOnIt() {
        val start = Instant.parse("2026-12-06T18:00:00Z")
        val history = History()
        history.add(start, 9.0)
        history.add(start.plusSeconds(1), 2.0)
        history.add(start.plusSeconds(2), 5.0)
        // A narrow graph: one point stands for 4.5 s, and the two older samples share it.
        val trace = Trace(w = 200f, h = 100f, windowSeconds = 600f, stroke = 1f)
        trace.update(history, generation = 1, floor = 0f, top = 10f, color = Color.White, fill = null)
        // The bucket's peak would put the head's old resting place at 9; the line ends at 2, where it rested.
        assertEquals(80f, trace.lastY, 1e-3f)
    }

    @Test
    fun theLineKeepsWhereTheHeadStoodWhenTheNextSnapshotCameEarly() {
        val start = Instant.parse("2026-12-06T18:00:00Z")
        fun ms(seconds: Double) = start.toEpochMilli() + (seconds * 1000).toLong()
        val samples = History()
        samples.add(start, 2.0)
        samples.add(start.plusSeconds(2), 4.0)
        samples.add(start.plusSeconds(4), 8.0)
        val path = LinePath()
        path.follow(samples, headMillis = Double.NaN, headValue = Float.NaN)
        // Fresh, it draws every sample but the newest, which the head is bringing in.
        assertEquals(listOf(ms(0.0) to 2f, ms(2.0) to 4f), path.points())

        // The next Snapshot comes early, while the head stood at 3.5 s and 6, short of the 8 at 4 s.
        samples.add(start.plusSeconds(5), 9.0)
        path.follow(samples, headMillis = ms(3.5).toDouble(), headValue = 6f)
        assertEquals(listOf(ms(0.0) to 2f, ms(2.0) to 4f, ms(3.5) to 6f), path.points())

        // Steady again: the head rested on its sample, and two Snapshots came in one frame.
        samples.add(start.plusSeconds(6), 1.0)
        samples.add(start.plusSeconds(7), 3.0)
        path.follow(samples, headMillis = ms(5.0).toDouble(), headValue = 9f)
        assertEquals(listOf(ms(0.0) to 2f, ms(2.0) to 4f, ms(3.5) to 6f, ms(5.0) to 9f, ms(6.0) to 1f), path.points())
    }

    private fun LinePath.points() = (0 until drawn.size).map { drawn.millisAt(it) to drawn.valueAt(it) }

    @Test
    fun theHeadWalksFromTheLastPointToTheNewestSampleOverTheGap() {
        val kept = 10_000L
        val newest = 12_000L
        assertEquals(10_000.0, headMillis(kept, newest, now = 12_000.0, cadenceSeconds = 2f), 1e-6)
        assertEquals(11_000.0, headMillis(kept, newest, now = 13_000.0, cadenceSeconds = 2f), 1e-6)
        assertEquals(12_000.0, headMillis(kept, newest, now = 14_000.0, cadenceSeconds = 2f), 1e-6)
        assertEquals("then it rests on the newest sample", 12_000.0, headMillis(kept, newest, now = 15_500.0, cadenceSeconds = 2f), 1e-6)
    }
}
