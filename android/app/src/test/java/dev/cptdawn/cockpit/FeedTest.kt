package dev.cptdawn.cockpit

import dev.cptdawn.cockpit.panel.lights
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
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
                Chip("systems", "\uDB81\uDC8B", "1 down", Tone.CRITICAL),
                Chip("queue", "\uDB82\uDD54", "2 waiting", Tone.WARN),
                Chip("harnesses", "\uDB81\uDEA9", "81%", Tone.WARN),
                Chip("lab", "\uDB80\uDD1C", "2/4", Tone.BUSY),
                Chip("ci", "\uDB80\uDD59", "1 red", Tone.CRITICAL),
            ),
            feed.chips,
        )
    }

    @Test
    fun aFullSnapshotCarriesEverySectionRowAndTheDocket() {
        val feed = readings("v1/full.json").feed!!

        // The Docket has its own panel, so it is no section of rows.
        assertEquals(listOf("Systems", "Queue", "Harnesses", "Lab", "CI"), feed.sections.map { it.title })
        assertEquals(
            listOf(Row.Text("docker", "down", Tone.CRITICAL), Row.Meter("stacks", 0.75, "3/4 up", Tone.WARN, until = null)),
            feed.sections[0].rows,
        )
        assertEquals(Row.Meter("claude 5h", 0.03, "3%", Tone.OK, Instant.parse("2026-12-07T20:14:31.250Z")), feed.sections[2].rows[0])
        assertEquals(6, feed.sections[2].rows.size)
        assertEquals(
            Section(
                "CI",
                listOf(Row.Text("OWNER/REPO", "red", Tone.CRITICAL), Row.Text("OWNER/OTHER-REPO", "unknown", Tone.MUTED)),
                error = "vps runners unreachable",
                staleSince = Instant.parse("2026-12-07T17:50:00Z"),
                green = 31,
                jobs = Jobs(queued = 3, running = 2, queuedSince = Instant.parse("2026-12-07T17:08:00Z")),
                runners = Runners(busy = 2, idle = 1, total = 4),
            ),
            feed.sections[4],
        )
        assertEquals(1, feed.sections[4].runners!!.away)
        assertEquals(
            Docket(
                Docket.Counts(
                    yours = Docket.Yours(triage = 4, build = 2, review = 3, openedToday = 2, closedToday = 5),
                    agents = Docket.Agents(waiting = 6, openedToday = 3, closedToday = 4),
                    parked = 3,
                    repos = listOf(Docket.Repo("OWNER/REPO", 4, 5), Docket.Repo("OWNER/OTHER-REPO", 3, 2), Docket.Repo("OWNER/THIRD-REPO", 2, 1)),
                ),
            ),
            feed.docket,
        )
        assertEquals(9, feed.docket!!.counts!!.yours.total)
        // Its rows keep the Host's names: the CI row is still the one its Alert names.
        assertEquals(mapOf((4 to 0) to Tone.CRITICAL), lights(listOf(Alert(Tone.CRITICAL, "CI OWNER/REPO red", "feed:ci:OWNER/REPO")), feed).rows)
    }

    @Test
    fun aStaleFeedKeepsWhatItCanReadAndMutesUnknownTones() {
        val feed = readings("v1/stale-feed.json").feed!!

        assertEquals(true, feed.stale)
        assertEquals(
            listOf(Chip("harnesses", "\uDB81\uDEA9", "32%", Tone.MUTED), Chip("later", "x", "a chip with no tone", Tone.MUTED)),
            feed.chips,
        )
        assertEquals(
            listOf(
                Section(
                    "Harnesses",
                    listOf(
                        Row.Meter("claude 5h", 0.5, "50%", Tone.WARN, Instant.parse("2026-12-06T17:59:00Z")),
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
    fun aFeedOfAnotherVersionIsNotReadAndTheRestOfTheSnapshotIs() {
        fun shown(version: String): Screen.Readings {
            val line = """{"version": 1, "generated_at": "2026-12-06T18:00:00Z", "system": {"uptime_seconds": 60},
                "bar_feed": {"stale": false, "feed": {"version": $version, "glance": [{"id": "a", "label": "a", "text": "1", "tone": "ok"}], "sections": []}}}"""
            return Screen.LinkLost.after(LinkEvent.Line(line)) as Screen.Readings
        }

        assertEquals(listOf("a"), shown("4").feed!!.chips.map { it.id })
        for (version in listOf("1", "2", "3", "5", "4.5", "\"4\"", "null")) {
            assertNull("version $version", shown(version).feed)
            assertEquals("version $version", 60L, shown(version).uptimeSeconds)
        }
    }

    @Test
    fun aStaleDocketKeepsItsLastCountsAndOneNeverReadHasNone() {
        val stale = withFeed("docket-stale.json").feed!!.docket!!
        assertEquals("github unreachable", stale.error)
        assertEquals(Instant.parse("2026-12-07T17:35:00Z"), stale.staleSince)
        assertEquals(9, stale.counts!!.yours.total)

        val down = withFeed("daemon-down.json").feed!!
        assertEquals(Docket(counts = null, error = "daemon down"), down.docket)
        assertEquals(null, down.sections.single { it.id == "ci" }.green)

        val longest = withFeed("docket-longest.json").feed!!.docket!!.counts!!
        assertEquals(29997, longest.yours.total)
        assertEquals(9999, longest.agents.waiting)
    }

    /** The CI section as the app reads it, its [member] set to [value]. */
    private fun ciWith(member: String, value: String): Section = withFeedSection("ci", member, value).feed!!.sections.single { it.id == "ci" }

    @Test
    fun ciReadsItsJobsAndRunnersOnlyAsWholeCountsAndAFeedWithoutThemHasNone() {
        // An empty queue has no oldest job, whatever the feed says; a time the app cannot read is left out.
        assertEquals(Jobs(queued = 0, running = 4), ciWith("jobs", """{"queued":0,"queued_since":"2026-12-07T17:08:00.000Z","running":4}""").jobs)
        assertEquals(Jobs(queued = 2, running = 0), ciWith("jobs", """{"queued":2,"queued_since":"42m","running":0}""").jobs)
        assertEquals(Jobs(queued = 2, running = 0), ciWith("jobs", """{"queued":2,"running":0}""").jobs)
        // A count that is missing, below 0 or fractional is no count: the panel shows none rather than a wrong one.
        for (jobs in listOf("""{"queued":3}""", """{"running":2}""", """{"queued":-1,"running":2}""", """{"queued":3,"running":1.5}""", """{"queued":"3","running":2}""", """"3 queued"""")) {
            assertNull(jobs, ciWith("jobs", jobs).jobs)
        }
        for (runners in listOf("""{"busy":2,"idle":1}""", """{"busy":2,"total":4}""", """{"busy":0,"idle":0,"total":0}""", """{"busy":-1,"idle":1,"total":4}""", """"2/4 busy"""")) {
            assertNull(runners, ciWith("runners", runners).runners)
        }
        // More runners busy and idle than the total says: they are all there, so they are the total.
        assertEquals(Runners(busy = 3, idle = 2, total = 5), ciWith("runners", """{"busy":3,"idle":2,"total":4}""").runners)

        val green = withFeed("ci-all-green.json").feed!!.sections.single { it.id == "ci" }
        assertEquals(Jobs(queued = 0, running = 0), green.jobs)
        assertEquals(Runners(busy = 0, idle = 7, total = 7), green.runners)
        val down = withFeed("daemon-down.json").feed!!.sections.single { it.id == "ci" }
        assertEquals(null to null, down.jobs to down.runners)
    }

    @Test
    fun aDocketWithACountItCannotReadHasNone() {
        // A count below 0 is no count: the Docket keeps none rather than show a wrong one.
        assertEquals(Docket(counts = null), withFeedSection("docket", "parked", "-1").feed!!.docket)
        assertEquals(Docket(counts = null), withFeedSection("docket", "agents", """{"opened_today":3,"closed_today":4}""").feed!!.docket)
    }

    @Test
    fun aFullSnapshotCarriesThePlayingTrackAndThePcsZone() {
        val screen = readings("v1/full.json")

        assertEquals(Track("Song A", listOf("Artist One", "Artist Two"), "Album A", playing = true, positionMs = 61_250, lengthMs = 215_000, rate = 1.0,
            colours = listOf(0xFFE0A030.toInt(), 0xFF2A3F8C.toInt(), 0xFFC04870.toInt())), screen.track)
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

    @Test
    fun eachRowKeepsTheHostsNameForItsAlertsBesideRowsAndSectionsTheAppSkips() {
        val snapshot = Json.parseToJsonElement(File(contract, "examples/v1/full.json").readText()).jsonObject
        // The Host names every row it walks: an untitled section and rows the app cannot read take names too.
        val sections = Json.parseToJsonElement(
            """
            [
              {"id": "lab", "rows": [{"kind": "text", "label": "weekly", "text": "1%", "tone": "ok"}]},
              {"id": "lab", "title": "lab", "rows": [
                {"kind": "gauge", "label": "weekly", "text": "?", "tone": "ok"},
                {"kind": "text", "label": "weekly", "text": "41%", "tone": "ok"},
                "not a row",
                {"kind": "text", "label": "weekly", "text": "99%", "tone": "critical"}
              ]}
            ]
            """,
        )
        val barFeed = snapshot.getValue("bar_feed").jsonObject
        val feed = JsonObject(barFeed.getValue("feed").jsonObject + ("sections" to sections))
        val line = JsonObject(snapshot + ("bar_feed" to JsonObject(barFeed + ("feed" to feed)))).toString()
        val readings = Screen.LinkLost.after(LinkEvent.Line(line)) as Screen.Readings

        assertEquals(listOf(listOf("41%", "99%")), readings.feed!!.sections.map { section -> section.rows.map { it.text } })
        // feed:lab:weekly is the untitled section's, :2 the gauge's: the 99% row is the fourth "weekly" the Host named.
        val critical = lights(listOf(Alert(Tone.CRITICAL, "lab weekly 99%", "feed:lab:weekly:4")), readings.feed)
        assertEquals(mapOf((0 to 1) to Tone.CRITICAL), critical.rows)
        assertEquals(mapOf((0 to 0) to Tone.WARN), lights(listOf(Alert(Tone.WARN, "lab weekly 41%", "feed:lab:weekly:3")), readings.feed).rows)
    }
}
