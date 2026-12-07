package dev.cptdawn.cockpit

import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

class GlanceTest {
    private val contract = File(System.getProperty("cockpit.contract") ?: "../../contract")

    private fun readings(path: String) =
        Screen.LinkLost.after(LinkEvent.Line(File(contract, "examples/$path").readText())) as Screen.Readings

    @Test
    fun theClockAndDateReadInThePcsZone() {
        val screen = readings("v1/full.json")

        // 18:00:01 UTC is 23:30:01 at the PC's +05:30: hours and minutes, no seconds.
        assertEquals("23:30", clockText(screen, fallback = ZoneOffset.UTC))
        assertEquals("Sunday 6 December 2026", dateText(screen, fallback = ZoneOffset.UTC))
    }

    @Test
    fun theFurthestZoneTheContractAllowsReads() {
        val line = """{"version": 1, "generated_at": "2026-12-06T18:00:00Z", "system": {}, "utc_offset_seconds": -64800}"""
        val screen = Screen.LinkLost.after(LinkEvent.Line(line)) as Screen.Readings

        assertEquals("00:00", clockText(screen, fallback = ZoneOffset.UTC))
    }

    @Test
    fun withoutThePcsZoneTheClockReadsInTheTabletsZone() {
        val screen = readings("v1/first-sample.json").at(Instant.parse("2026-12-06T23:59:30Z")) as Screen.Readings

        assertEquals("01:59", clockText(screen, fallback = ZoneOffset.ofHours(2)))
        assertEquals("Monday 7 December 2026", dateText(screen, fallback = ZoneOffset.ofHours(2)))
    }
}
