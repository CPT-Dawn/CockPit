package dev.cptdawn.cockpit

import java.io.File
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class HostClockTest {
    private val contract = File(System.getProperty("cockpit.contract") ?: "../../contract")
    private val snapshotTime = Instant.parse("2026-12-06T18:00:01.250Z")

    @Test
    fun hasNoTimeUntilTheHostSendsOne() {
        assertNull(HostClock().now(monotonicMillis = 5_000))
    }

    @Test
    fun runsOnFromTheSnapshotTimeByTheMonotonicClock() {
        val clock = HostClock()
        clock.heard(snapshotTime, monotonicMillis = 10_000)

        assertEquals(Instant.parse("2026-12-06T18:00:02.750Z"), clock.now(monotonicMillis = 11_500))
        assertEquals(Instant.parse("2026-12-06T18:10:01.250Z"), clock.now(monotonicMillis = 610_000))
    }

    @Test
    fun eachNewSnapshotTimeSetsTheClockAgain() {
        val clock = HostClock()
        clock.heard(snapshotTime, monotonicMillis = 10_000)
        // The tablet's monotonic clock ran slow against the PC's: the Host's time wins.
        clock.heard(Instant.parse("2026-12-06T18:00:05.250Z"), monotonicMillis = 13_000)

        assertEquals(Instant.parse("2026-12-06T18:00:06.250Z"), clock.now(monotonicMillis = 14_000))
    }

    @Test
    fun hearingTheSameSnapshotTimeAgainDoesNotSetTheClockBack() {
        val clock = HostClock()
        clock.heard(snapshotTime, monotonicMillis = 10_000)
        clock.heard(snapshotTime, monotonicMillis = 12_000)

        assertEquals(Instant.parse("2026-12-06T18:00:04.250Z"), clock.now(monotonicMillis = 13_000))
    }

    @Test
    fun theScreenShowsTheTimeItIsGivenAndKeepsTheSnapshotTime() {
        val first = Screen.LinkLost.after(LinkEvent.Line(File(contract, "examples/v1/full.json").readText())) as Screen.Readings
        val later = first.at(Instant.parse("2026-12-06T18:00:09Z")) as Screen.Readings

        assertEquals(snapshotTime, first.time)
        assertEquals(Instant.parse("2026-12-06T18:00:09Z"), later.time)
        assertEquals(snapshotTime, later.generatedAt)
        assertEquals(first.copy(time = later.time), later)
    }

    @Test
    fun theTimeChangesNoOtherScreen() {
        val now = Instant.parse("2026-12-06T18:00:09Z")

        assertSame(Screen.LinkLost, Screen.LinkLost.at(now))
        assertEquals(Screen.UpdateApp("2"), Screen.UpdateApp("2").at(now))
    }

    @Test
    fun theScreenWakesOnlyForTheNextMinuteOrPageTurnNeverEachSecond() {
        // Epoch second 1_000_000_000 starts a page turn (a multiple of 8) but no minute.
        val turn = Instant.ofEpochSecond(1_000_000_000)
        assertEquals(8_000L, untilNextTick(turn))
        assertEquals(7_750L, untilNextTick(turn.plusMillis(250)))
        // A minute starts at epoch second 1_000_000_020, before the turn at 1_000_000_024.
        assertEquals(1_500L, untilNextTick(Instant.ofEpochSecond(1_000_000_018, 500_000_000)))
        assertEquals(4_000L, untilNextTick(Instant.ofEpochSecond(1_000_000_020)))
        // Every wake lands on a minute or a page turn, never on a plain second.
        for (ms in 0L until 120_000L step 250) {
            val wake = turn.toEpochMilli() + ms + untilNextTick(turn.plusMillis(ms))
            assertTrue("at +$ms ms", wake % 60_000L == 0L || wake % 8_000L == 0L)
        }
    }
}
