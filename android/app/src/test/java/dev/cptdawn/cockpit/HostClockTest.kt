package dev.cptdawn.cockpit

import java.io.File
import dev.cptdawn.cockpit.panel.orbitStep
import dev.cptdawn.cockpit.panel.pageTurn
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class HostClockTest {
    private fun clockAt(t: Instant, offset: ZoneOffset) = DateTimeFormatter.ofPattern("dd HH:mm").format(t.atOffset(offset))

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

    // Epoch second 1_000_000_020 starts a UTC minute; page turns fall on multiples of 8 (…016, …024, …032).
    private val minute = 1_000_000_020L

    private fun at(second: Long, millis: Long = 0) = Instant.ofEpochSecond(second, millis * 1_000_000)

    @Test
    fun theScreenWakesForTheNextMinuteOrPageTurnWhicheverIsFirst() {
        assertEquals(4_000L, untilNextTick(at(minute), ZoneOffset.UTC, emptyList()))
        assertEquals(7_750L, untilNextTick(at(minute + 4, 250), ZoneOffset.UTC, emptyList()))
        assertEquals(1_500L, untilNextTick(at(minute - 2, 500), ZoneOffset.UTC, emptyList()))
    }

    @Test
    fun theScreenWakesWhenTheFrameStepsAlongItsOrbit() {
        // …170 is an orbit step (a multiple of 90 s) but neither a minute nor a page turn.
        assertEquals(500L, untilNextTick(at(minute + 149, 500), ZoneOffset.UTC, emptyList()))
    }

    @Test
    fun theClocksMinuteFallsWhereThePcsOffsetPutsIt() {
        // At +00:00:30 the PC's minute starts 30 s into the UTC one, before the page turn at …056.
        assertEquals(500L, untilNextTick(at(minute + 29, 500), ZoneOffset.ofTotalSeconds(30), emptyList()))
        assertNotEquals("the PC's clock moves on then", clockAt(at(minute + 29, 999), ZoneOffset.ofTotalSeconds(30)), clockAt(at(minute + 30), ZoneOffset.ofTotalSeconds(30)))
    }

    @Test
    fun aCountdownWakesTheScreenWhenItsOwnMinuteRollsOver() {
        val reset = at(minute + 125)
        // From …024, 121 s before the reset: in 1 s it reads 0h 02m, sooner than the page turn at …032.
        val now = at(minute + 4)
        val wake = untilNextTick(now, ZoneOffset.UTC, listOf(reset))
        assertEquals(1_000L, wake)
        assertEquals("0h 03m", countdown(reset, now.plusMillis(wake - 1)))
        assertEquals("0h 02m", countdown(reset, now.plusMillis(wake)))
        // In its last minute it wakes for the reset itself, when it reads "now".
        assertEquals(1_000L, untilNextTick(at(minute + 124), ZoneOffset.UTC, listOf(reset)))
        // A reset already past wakes nothing.
        assertEquals(4_000L, untilNextTick(at(minute), ZoneOffset.UTC, listOf(at(minute - 10))))
    }

    @Test
    fun theScreenNeverWakesOnAPlainSecond() {
        val offset = ZoneOffset.ofTotalSeconds(30)
        val resets = listOf(at(minute + 125, 300), at(minute + 3_000, 900))
        for (ms in 0L until 240_000L step 250) {
            val now = at(minute, ms)
            val wake = now.plusMillis(untilNextTick(now, offset, resets))
            val shows = { t: Instant -> listOf(clockAt(t, offset), pageTurn(t.epochSecond).toString(), orbitStep(t.epochSecond).toString()) + resets.map { countdown(it, t) } }
            // Something shown changes at the wake, and nothing before it.
            assertNotEquals("at +$ms ms", shows(wake.minusMillis(1)), shows(wake))
            assertEquals("at +$ms ms", shows(now), shows(wake.minusMillis(1)))
        }
    }

    @Test
    fun theReadingsShownSayWhenTheScreenNextChanges() {
        val full = Screen.LinkLost.after(LinkEvent.Line(File(contract, "examples/v1/full.json").readText())) as Screen.Readings
        val reset = at(minute + 125)
        val meter = Row.Meter("claude 5h", 0.2, "20%", Tone.OK, reset)
        val shown = full.copy(utcOffset = ZoneOffset.ofTotalSeconds(30), feed = BarFeed(stale = false, chips = emptyList(), sections = listOf(Section("Harnesses", listOf(meter)))))
        assertEquals(1_000L, shown.untilNextTick(at(minute + 4), fallback = ZoneOffset.UTC))
        assertEquals(500L, shown.untilNextTick(at(minute + 29, 500), fallback = ZoneOffset.UTC))
        // Without the PC's zone, the clock reads in the tablet's, and so does its minute.
        assertEquals(4_000L, shown.copy(utcOffset = null, feed = null).untilNextTick(at(minute), fallback = ZoneOffset.UTC))
        assertEquals(500L, shown.copy(utcOffset = null, feed = null).untilNextTick(at(minute + 29, 500), fallback = ZoneOffset.ofTotalSeconds(30)))
    }
}
