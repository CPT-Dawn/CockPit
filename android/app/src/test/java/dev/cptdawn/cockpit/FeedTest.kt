package dev.cptdawn.cockpit

import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FeedTest {
    private val contract = File(System.getProperty("cockpit.contract") ?: "../../contract")

    private fun readings(path: String) =
        Screen.LinkLost.after(LinkEvent.Line(File(contract, "examples/$path").readText())) as Screen.Readings

    @Test
    fun aFullSnapshotCarriesEveryGlanceChipWithItsTone() {
        val feed = readings("v1/full.json").feed!!

        assertEquals(false, feed.stale)
        assertEquals(
            listOf(
                Chip("claude", "\uDB81\uDEA9", "32%", Tone.OK),
                Chip("agy", "\uDB80\uDEAD", "99%", Tone.CRITICAL),
                Chip("factory", "\uDB80\uDE0F", "2 working", Tone.BUSY),
                Chip("ci", "\uDB80\uDD59", "1 failing", Tone.WARN),
                Chip("lab", "\uDB80\uDD1C", "3/3 \uDB82\uDD89 0 \uDB80\uDDBC 4", Tone.MUTED),
            ),
            feed.chips,
        )
    }

    @Test
    fun aFullSnapshotCarriesEverySectionAndRow() {
        val feed = readings("v1/full.json").feed!!

        assertEquals(
            listOf(
                Section(
                    "Claude",
                    listOf(
                        Row.Meter("5h", 0.03, "3%", Tone.OK, Instant.parse("2026-12-06T20:14:31.250Z")),
                        Row.Meter("weekly", 0.32, "32%", Tone.OK, Instant.parse("2026-12-08T11:00:00Z")),
                    ),
                ),
                Section(
                    "Factory",
                    listOf(
                        Row.Text("lead-a", "waiting: ci OWNER/REPO#1198", Tone.MUTED),
                        Row.Text("lead-b", "working", Tone.BUSY),
                        Row.Text("queue", "empty", Tone.MUTED),
                    ),
                    note = "2 leads",
                ),
                Section(
                    "CI",
                    listOf(Row.Meter("runners", 0.9, "9/10 busy", Tone.CRITICAL, until = null)),
                    error = "2 runners missing",
                    staleSince = Instant.parse("2026-12-06T17:50:00Z"),
                ),
            ),
            feed.sections,
        )
    }

    @Test
    fun aStaleFeedKeepsWhatItCanReadAndMutesUnknownTones() {
        val feed = readings("v1/stale-feed.json").feed!!

        assertEquals(true, feed.stale)
        assertEquals(
            listOf(Chip("claude", "\uDB81\uDEA9", "32%", Tone.MUTED), Chip("later", "x", "a chip with no tone", Tone.MUTED)),
            feed.chips,
        )
        assertEquals(
            listOf(
                Section(
                    "Claude",
                    listOf(
                        Row.Meter("5h", 0.5, "50%", Tone.WARN, Instant.parse("2026-12-06T17:59:00Z")),
                        Row.Meter("no reset time", 0.5, "50%", Tone.WARN, until = null),
                    ),
                ),
                Section("a section without an id or rows", emptyList()),
            ),
            feed.sections,
        )
    }

    @Test
    fun aSnapshotWithoutAFeedOrTrackHasNeither() {
        val screen = readings("v1/first-sample.json")

        assertNull(screen.feed)
        assertNull(screen.track)
        assertNull(screen.utcOffset)
    }

    @Test
    fun aSnapshotCarryingTheCockpitFeedV2ReadsEveryChipSectionAndRow() {
        val feed = readings("v1/cockpit-feed.json").feed!!

        assertEquals(false, feed.stale)
        assertEquals(
            listOf("systems" to "1 down", "leads" to "3 running", "queue" to "2 waiting", "harnesses" to "81%", "host" to "62%", "lab" to "2/4", "ci" to "1 red"),
            feed.chips.map { it.id to it.text },
        )
        assertEquals(listOf(Tone.CRITICAL, Tone.BUSY, Tone.WARN, Tone.WARN, Tone.OK, Tone.BUSY, Tone.CRITICAL), feed.chips.map { it.tone })
        assertEquals(listOf("Systems", "Leads", "Queue", "Harnesses", "Host", "Lab", "CI"), feed.sections.map { it.title })
        assertEquals(
            listOf(Row.Text("docker", "down", Tone.CRITICAL), Row.Meter("stacks", 0.75, "3/4 up", Tone.WARN, until = null)),
            feed.sections[0].rows,
        )
        assertEquals(Row.Meter("claude 5h", 0.03, "3%", Tone.OK, Instant.parse("2026-12-07T20:14:31.250Z")), feed.sections[3].rows[0])
        assertEquals(6, feed.sections[3].rows.size)
        assertEquals(
            Section(
                "CI",
                listOf(Row.Text("OWNER/REPO", "red", Tone.CRITICAL), Row.Text("OWNER/OTHER-REPO", "green", Tone.OK)),
                error = "vps runners unreachable",
                staleSince = Instant.parse("2026-12-07T17:50:00Z"),
            ),
            feed.sections[6],
        )
    }

    @Test
    fun aFeedOfAnotherVersionIsNotRead() {
        val line = """{"version": 1, "generated_at": "2026-12-06T18:00:00Z", "system": {},
            "bar_feed": {"stale": false, "feed": {"version": 3, "glance": [{"id": "a", "label": "a", "text": "1", "tone": "ok"}], "sections": []}}}"""

        assertNull((Screen.LinkLost.after(LinkEvent.Line(line)) as Screen.Readings).feed)
    }

    @Test
    fun aFullSnapshotCarriesThePlayingTrackAndThePcsZone() {
        val screen = readings("v1/full.json")

        assertEquals(Track("Song A", listOf("Artist One", "Artist Two"), "Album A", playing = true, positionMs = 61_250, lengthMs = 215_000, rate = 1.0), screen.track)
        assertEquals(ZoneOffset.ofHoursMinutes(5, 30), screen.utcOffset)
    }

    @Test
    fun aLiveStreamHasAPositionAndNoLength() {
        val track = readings("v1/track-live.json").track!!

        assertEquals(5_423_000L, track.positionMs)
        assertNull(track.lengthMs)
        assertEquals(1.0, track.rate, 0.0)
    }

    @Test
    fun aPlayerWithoutAPositionHasNone() {
        val track = readings("v1/track-no-position.json").track!!

        assertNull(track.positionMs)
        assertEquals(215_000L, track.lengthMs)
    }
}
