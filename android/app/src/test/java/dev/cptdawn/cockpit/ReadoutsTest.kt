package dev.cptdawn.cockpit

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadoutsTest {
    @Test
    fun aWaitReadsInHoursAndMinutesRoundedDownAndNeverPastItsPlace() {
        val since = Instant.parse("2026-12-08T08:59:54Z")
        assertEquals("0h 00m", waited(since, since))
        assertEquals("0h 00m", waited(since, since.plusSeconds(59)))
        assertEquals("0h 01m", waited(since, since.plusSeconds(60)))
        assertEquals("1h 23m", waited(since, since.plusSeconds(83 * 60 + 59)))
        assertEquals("62h 14m", waited(since, since.plusSeconds(62 * 3_600 + 14 * 60)))
        // A job queued after the Snapshot was made (the clocks of two machines) has not waited yet.
        assertEquals("0h 00m", waited(since, since.minusSeconds(90)))
        // However long ago, the wait keeps to four digits of hours, so it fits its place.
        assertEquals("9999h 59m", waited(Instant.parse("2020-01-01T00:00:00Z"), since))
    }

    @Test
    fun ratesReadInDecimalUnitsWithTheUnitApart() {
        assertEquals(Readout("--", "B/s"), rate(null))
        assertEquals(Readout("0", "B/s"), rate(0.0))
        assertEquals(Readout("940", "B/s"), rate(940.0))
        assertEquals(Readout("9.6", "kB/s"), rate(9_600.0))
        assertEquals(Readout("133", "kB/s"), rate(133_400.0))
        assertEquals(Readout("1.1", "MB/s"), rate(1_100_000.0))
        assertEquals(Readout("245", "MB/s"), rate(245_000_000.0))
        assertEquals(Readout("2.10", "GB/s"), rate(2_100_000_000.0))
        assertEquals(Readout("14.7", "GB/s"), rate(14_700_000_000.0))
        assertEquals(Readout("1.0", "kB/s"), rate(999.6))
        assertEquals(Readout("1.0", "MB/s"), rate(999_600.0))
        assertEquals(Readout("100", "MB/s"), rate(99_960_000.0))
        assertEquals(Readout("1.00", "TB/s"), rate(999_600_000_000.0))
        assertEquals(Readout(">999", "EB/s"), rate(1e40))
        // However big, a rate's number fits the readout's four-character room.
        for (power in 0..24) for (mantissa in listOf(1.0, 9.96, 99.96, 999.6)) {
            val shown = rate(mantissa * Math.pow(10.0, power.toDouble())).number
            assertTrue("$shown at 10^$power", shown.length <= 4)
        }
    }

    @Test
    fun aCountdownReadsHoursAndMinutesRoundedUpWithHoursPastADay() {
        val now = Instant.parse("2026-12-06T18:00:00Z")
        assertEquals("0h 30m", countdown(now.plusSeconds(29 * 60 + 5), now))
        assertEquals("0h 47m", countdown(now.plusSeconds(47 * 60), now))
        assertEquals("2h 36m", countdown(now.plusSeconds(2 * 3_600 + 35 * 60 + 59), now))
        assertEquals("38h 00m", countdown(now.plusSeconds(86_400 + 14 * 3_600), now))
        assertEquals("62h 14m", countdown(now.plusSeconds(62 * 3_600 + 13 * 60 + 1), now))
        // The last minute reads as one, down to its last second.
        assertEquals("0h 01m", countdown(now.plusSeconds(60), now))
        assertEquals("0h 01m", countdown(now.plusSeconds(1), now))
        assertEquals("0h 01m", countdown(now.plusMillis(1), now))
        assertEquals("0h 02m", countdown(now.plusSeconds(61), now))
        assertEquals("now", countdown(now, now))
        assertEquals("now", countdown(now.minusSeconds(5), now))
    }

    @Test
    fun aCountdownTicksOnceAMinuteAndNeverShowsDaysOrSeconds() {
        val now = Instant.parse("2026-12-06T18:00:00Z")
        for (away in listOf(59L, 3_600L + 1, 2 * 3_600 + 35 * 60 + 10L, 86_400L + 1, 6 * 86_400 + 23 * 3_600 + 59 * 60 + 59L)) {
            // Within a minute it holds; a minute on it has moved.
            val minuteStart = (away - 1) / 60 * 60 + 1
            assertEquals("$away s away", countdown(now.plusSeconds(minuteStart), now), countdown(now.plusSeconds(minuteStart + 59), now))
            assertNotEquals("$away s away", countdown(now.plusSeconds(away), now), countdown(now.plusSeconds(away + 60), now))
        }
        for (away in (1L..200_000L step 37) + 7L * 86_400) {
            val text = countdown(now.plusSeconds(away), now)
            assertTrue("$away s away reads '$text'", Regex("""\d+h \d\dm""").matches(text))
        }
    }

    @Test
    fun uptimeReadsHoursAndMinutesWithHoursPastADay() {
        assertEquals("10h 45m", uptime(10 * 3_600 + 45 * 60 + 12))
        assertEquals("76h 00m", uptime(3 * 86_400 + 4 * 3_600 + 59))
        assertEquals("74h 12m", uptime(74 * 3_600 + 12 * 60))
        assertEquals("0h 00m", uptime(59))
        assertEquals("1000h 01m", uptime(1_000 * 3_600 + 60))
    }

    @Test
    fun aTextCountsItsNumbersFromTheOldTextToTheNew() {
        assertEquals("3%", countText("3%", "32%", 0f))
        assertEquals("18%", countText("3%", "32%", 0.5f))
        assertEquals("32%", countText("3%", "32%", 1f))
        assertEquals("each number keeps the new text's decimals", "1.88 GB", countText("1.5 GB", "2.25 GB", 0.5f))
        assertEquals("texts of another shape do not count", "idle", countText("4/10 busy", "idle", 0.5f))
        assertEquals("5h 42% · weekly 50%", countText("5h 40% · weekly 0%", "5h 44% · weekly 100%", 0.5f))
        assertEquals("a sign belongs to its number", "18%", countText("+3%", "32%", 0.5f))
        assertEquals("+7 MB", countText("-4 MB", "+18 MB", 0.5f))
        assertEquals("a number past a double's range reads the new text", "1" + "0".repeat(400) + "%", countText("9" + "0".repeat(400) + "%", "1" + "0".repeat(400) + "%", 0.5f))
    }

    @Test
    fun onlyQuantitiesCountAnyOtherNumberSwitchesStraightToItsNewValue() {
        // An identifier never counts through the ones between: a wait on #1198 never shows #1199.
        assertEquals("waiting: ci OWNER/REPO#1200", countText("waiting: ci OWNER/REPO#1198", "waiting: ci OWNER/REPO#1200", 0.5f))
        assertEquals("t14-r2 working", countText("t12-r1 working", "t14-r2 working", 0.5f))
        assertEquals("v1.4", countText("v1.2", "v1.4", 0.5f))
        // A bare number or a count of slots is no measure the text names: in doubt, it switches.
        assertEquals("9/10 busy", countText("4/10 busy", "9/10 busy", 0.5f))
        assertEquals("4 working", countText("2 working", "4 working", 0.5f))
        // An identifier that changes beside a quantity: the whole text switches, the quantity with it.
        assertEquals("#1200 80%", countText("#1198 40%", "#1200 80%", 0.5f))
        // A quantity beside an identifier that stays counts; the identifier holds still.
        assertEquals("#1198 60%", countText("#1198 40%", "#1198 80%", 0.5f))
        assertEquals("12 MiB", countText("4 MiB", "20 MiB", 0.5f))
    }
}
