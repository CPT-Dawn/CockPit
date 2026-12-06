package dev.cptdawn.cockpit

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadoutsTest {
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
    fun aCountdownIsShortAndTicksSecondsInItsLastHour() {
        val now = Instant.parse("2026-12-06T18:00:00Z")
        assertEquals("29m 05s", countdown(now.plusSeconds(29 * 60 + 5), now))
        assertEquals("2h 35m", countdown(now.plusSeconds(2 * 3_600 + 35 * 60 + 59), now))
        assertEquals("1d 14h", countdown(now.plusSeconds(86_400 + 14 * 3_600), now))
        assertEquals("now", countdown(now, now))
    }

    @Test
    fun uptimeCountsDaysOnceItPassesOne() {
        assertEquals("10 h 45 min", uptime(10 * 3_600 + 45 * 60 + 12))
        assertEquals("3 d 4 h", uptime(3 * 86_400 + 4 * 3_600 + 59))
    }
}
