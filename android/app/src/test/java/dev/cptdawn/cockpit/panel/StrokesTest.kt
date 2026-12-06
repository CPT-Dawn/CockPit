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
        // Full width at one sample a second: 601 one-second buckets, 600 segments between them.
        val trace = Trace(w = 1_280f, h = 100f, windowSeconds = 600f, stroke = 1f)
        trace.update(history, generation = 1, floor = 0f, top = 10f, color = Color.White, fill = null)
        assertEquals(600, trace.segments)
    }
}
