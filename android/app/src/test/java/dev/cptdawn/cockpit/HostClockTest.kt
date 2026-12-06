package dev.cptdawn.cockpit

import java.io.File
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
}
