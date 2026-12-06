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

        // 18:00:01 UTC is 23:30:01 at the PC's +05:30.
        assertEquals("23:30:01", clockText(screen, fallback = ZoneOffset.UTC))
        assertEquals("Sunday 6 December 2026", dateText(screen, fallback = ZoneOffset.UTC))
    }

    @Test
    fun theFurthestZoneTheContractAllowsReads() {
        val line = """{"version": 1, "generated_at": "2026-12-06T18:00:00Z", "system": {}, "utc_offset_seconds": -64800}"""
        val screen = Screen.LinkLost.after(LinkEvent.Line(line)) as Screen.Readings

        assertEquals("00:00:00", clockText(screen, fallback = ZoneOffset.UTC))
    }

    @Test
    fun withoutThePcsZoneTheClockReadsInTheTabletsZone() {
        val screen = readings("v1/first-sample.json").at(Instant.parse("2026-12-06T23:59:30Z")) as Screen.Readings

        assertEquals("01:59:30", clockText(screen, fallback = ZoneOffset.ofHours(2)))
        assertEquals("Monday 7 December 2026", dateText(screen, fallback = ZoneOffset.ofHours(2)))
    }

    @Test
    fun countdownsTickWithTheClock() {
        val screen = readings("v1/full.json")
        val sections = { now: Instant -> glance(screen.feed!!, now).filter { it.text.startsWith("5h") || it.text.startsWith("weekly") }.map { it.text } }

        assertEquals(
            listOf("5h 3% · resets in 2 h 14 min", "weekly 32% · resets in 1 d 16 h"),
            sections(screen.time),
        )
        assertEquals(
            listOf("5h 3% · resets in 14 min 31 s", "weekly 32% · resets in 1 d 15 h"),
            sections(Instant.parse("2026-12-06T20:00:00Z")),
        )
        assertEquals(
            listOf("5h 3% · resets in 0 min 1 s", "weekly 32% · resets in 1 d 14 h"),
            sections(Instant.parse("2026-12-06T20:14:30.250Z")),
        )
        assertEquals(
            listOf("5h 3% · resetting", "weekly 32% · resets in 1 d 14 h"),
            sections(Instant.parse("2026-12-06T20:14:31.250Z")),
        )
    }

    @Test
    fun everyChipAndSectionIsShownInItsTone() {
        val screen = readings("v1/full.json")

        assertEquals(
            listOf(
                Shown("claude 32%", Tone.OK, Shown.Kind.CHIP),
                Shown("agy 99%", Tone.CRITICAL, Shown.Kind.CHIP),
                Shown("factory 2 working", Tone.BUSY, Shown.Kind.CHIP),
                Shown("ci 1 failing", Tone.WARN, Shown.Kind.CHIP),
                Shown("lab 3/3 \uDB82\uDD89 0 \uDB80\uDDBC 4", Tone.MUTED, Shown.Kind.CHIP),
                Shown("Claude", Tone.MUTED, Shown.Kind.TITLE),
                Shown("5h 3% · resets in 2 h 14 min", Tone.OK, Shown.Kind.ROW),
                Shown("weekly 32% · resets in 1 d 16 h", Tone.OK, Shown.Kind.ROW),
                Shown("Factory · 2 leads", Tone.MUTED, Shown.Kind.TITLE),
                Shown("lead-a waiting: ci OWNER/REPO#1198", Tone.MUTED, Shown.Kind.ROW),
                Shown("lead-b working", Tone.BUSY, Shown.Kind.ROW),
                Shown("queue empty", Tone.MUTED, Shown.Kind.ROW),
                Shown("CI · 2 runners missing · stale since 23:20", Tone.WARN, Shown.Kind.TITLE),
                Shown("runners 9/10 busy", Tone.CRITICAL, Shown.Kind.ROW),
            ),
            glance(screen.feed!!, screen.time, zone = ZoneOffset.ofHoursMinutes(5, 30)),
        )
    }

    @Test
    fun aStaleFeedSaysSoFirst() {
        val screen = readings("v1/stale-feed.json")

        assertEquals(Shown("Factory feed is stale", Tone.WARN, Shown.Kind.TITLE), glance(screen.feed!!, screen.time).first())
    }

    @Test
    fun theTrackShowsWhetherItPlays() {
        assertEquals("Playing Song A · Artist One, Artist Two · Album A", trackText(Track("Song A", listOf("Artist One", "Artist Two"), "Album A", playing = true)))
        assertEquals("Paused Song B", trackText(Track("Song B", emptyList(), null, playing = false)))
    }
}
