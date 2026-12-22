package dev.cptdawn.cockpit

import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

class WakesTest {
    private val contract = File(System.getProperty("cockpit.contract") ?: "../../contract")
    private val full = Screen.LinkLost.after(LinkEvent.Line(File(contract, "examples/v1/full.json").readText())) as Screen.Readings

    // Epoch second 1_000_000_020 starts a UTC minute; page turns fall on multiples of 8 (…016, …024, …032).
    private val minute = 1_000_000_020L

    /** The wakes pending, as delays from when each was planned. */
    private val pending = mutableListOf<Long>()
    private val wakes = Wakes(post = { pending += it }, cancel = { pending.clear() }, zone = { ZoneOffset.UTC })

    private fun withReset(reset: Instant) =
        full.copy(utcOffset = ZoneOffset.UTC, feed = BarFeed(stale = false, chips = emptyList(), sections = listOf(Section("Harnesses", listOf(Row.Meter("claude 5h", 0.2, "20%", Tone.OK, reset))))))

    @Test
    fun aSnapshotWithANewResetReplansTheWakeForItsMinute() {
        wakes.plan(full.copy(utcOffset = ZoneOffset.UTC, feed = null), Instant.ofEpochSecond(minute))
        assertEquals(listOf(4_000L), pending)
        // A Snapshot a second later brings a reset 121 s away: its countdown rolls over to 0h 02m in 1 s, before the page turn.
        wakes.plan(withReset(Instant.ofEpochSecond(minute + 122)), Instant.ofEpochSecond(minute + 1))
        assertEquals(listOf(1_000L), pending)
    }

    @Test
    fun aSnapshotWithANewOffsetReplansTheWakeForThePcsMinute() {
        // At …049 in UTC the next change is the page turn at …056.
        wakes.plan(full.copy(utcOffset = ZoneOffset.UTC, feed = null), Instant.ofEpochSecond(minute + 29))
        assertEquals(listOf(7_000L), pending)
        // At +00:00:30 the PC's minute starts at …050, a second on.
        wakes.plan(full.copy(utcOffset = ZoneOffset.ofTotalSeconds(30), feed = null), Instant.ofEpochSecond(minute + 29))
        assertEquals(listOf(1_000L), pending)
    }

    @Test
    fun aSnapshotFromJustBeforeTheMinuteWakesAtOnceWhenTheMinuteHasPassed() {
        // A Snapshot generated 5 ms before the minute is shown 10 ms after it: the screen still reads
        // the old minute, so the wake comes at once, not at the page turn 4 s on.
        val generated = Instant.ofEpochMilli(minute * 1_000 - 5)
        wakes.plan(full.copy(utcOffset = ZoneOffset.UTC, feed = null, time = generated, generatedAt = generated), Instant.ofEpochMilli(minute * 1_000 + 10))
        assertEquals(listOf(0L), pending)
    }

    @Test
    fun withoutReadingsOrTheHostsTimeItLooksAgainInASecond() {
        wakes.plan(Screen.LinkLost, Instant.ofEpochSecond(minute))
        assertEquals(listOf(1_000L), pending)
        wakes.plan(full, null)
        assertEquals(listOf(1_000L), pending)
    }
}
