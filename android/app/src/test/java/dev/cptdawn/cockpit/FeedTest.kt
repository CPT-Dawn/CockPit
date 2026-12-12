package dev.cptdawn.cockpit

import dev.cptdawn.cockpit.panel.lights
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
            "bar_feed": {"stale": false, "feed": {"version": 5, "glance": [{"id": "a", "label": "a", "text": "1", "tone": "ok"}], "sections": []}}}"""

        assertNull((Screen.LinkLost.after(LinkEvent.Line(line)) as Screen.Readings).feed)
    }

    @Test
    fun aSnapshotCarryingTheCockpitFeedV3ReadsItsDocketAndCountsCisGreenRepos() {
        val feed = readings("v1/cockpit-feed-v3.json").feed!!

        assertEquals(listOf("systems", "leads", "queue", "harnesses", "lab", "ci"), feed.chips.map { it.id })
        // The Docket has its own panel, so it is no section of rows.
        assertEquals(listOf("Systems", "Leads", "Queue", "Harnesses", "Lab", "CI"), feed.sections.map { it.title })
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
            feed.sections[5],
        )
        assertEquals(1, feed.sections[5].runners!!.away)
        assertEquals(
            Docket(
                Docket.Counts(
                    yours = Docket.Yours(triage = 4, build = 2, review = 3, openedToday = 2, closedToday = 5),
                    agents = Docket.Agents(waiting = 6, inProgress = 2, openedToday = 3, closedToday = 4),
                    parked = 3,
                    repos = listOf(Docket.Repo("OWNER/REPO", 4, 5), Docket.Repo("OWNER/OTHER-REPO", 3, 2), Docket.Repo("OWNER/THIRD-REPO", 2, 1)),
                ),
            ),
            feed.docket,
        )
        assertEquals(9, feed.docket!!.counts!!.yours.total)
        assertEquals(8, feed.docket!!.counts!!.agents.total)
        // Its rows keep the Host's names: the CI row is still the one its Alert names.
        assertEquals(mapOf((5 to 0) to Tone.CRITICAL), lights(listOf(Alert(Tone.CRITICAL, "CI OWNER/REPO red", "feed:ci:OWNER/REPO")), feed).rows)
    }

    @Test
    fun aSnapshotCarryingTheCockpitFeedV4ReadsNoLeadsAndADocketWithoutAgentsInProgress() {
        val feed = readings("v1/cockpit-feed-v4.json").feed!!

        assertEquals(listOf("systems", "queue", "harnesses", "lab", "ci"), feed.chips.map { it.id })
        assertEquals(listOf("Systems", "Queue", "Harnesses", "Lab", "CI"), feed.sections.map { it.title })
        assertEquals(
            Docket.Counts(
                yours = Docket.Yours(triage = 4, build = 2, review = 3, openedToday = 2, closedToday = 5),
                agents = Docket.Agents(waiting = 6, inProgress = null, openedToday = 3, closedToday = 4),
                parked = 3,
                repos = listOf(Docket.Repo("OWNER/REPO", 4, 5), Docket.Repo("OWNER/OTHER-REPO", 3, 2), Docket.Repo("OWNER/THIRD-REPO", 2, 1)),
            ),
            feed.docket!!.counts,
        )
        // Agents' are the waiting issues alone.
        assertEquals(6, feed.docket.counts!!.agents.total)
        // One fewer section before CI, and its row is still the one its Alert names.
        assertEquals(mapOf((4 to 0) to Tone.CRITICAL), lights(listOf(Alert(Tone.CRITICAL, "CI OWNER/REPO red", "feed:ci:OWNER/REPO")), feed).rows)

        // A v4 feed that sends in_progress anyway still counts none; a v3 one keeps it.
        assertNull(withFeedV4Docket("agents", "in_progress", 2).feed!!.docket!!.counts!!.agents.inProgress)
        assertEquals(2, readings("v1/cockpit-feed-v3.json").feed!!.docket!!.counts!!.agents.inProgress)

        val stale = withFeedV4("docket-stale.json").feed!!.docket!!
        assertEquals("github unreachable", stale.error)
        assertEquals(6, stale.counts!!.agents.total)
        assertEquals(Docket(counts = null, error = "daemon down"), withFeedV4("daemon-down.json").feed!!.docket)
        val longest = withFeedV4("docket-longest.json").feed!!.docket!!.counts!!
        assertEquals(29997, longest.yours.total)
        assertEquals(9999, longest.agents.total)
    }

    @Test
    fun aV3DocketWithoutAgentsInProgressHasNoCounts() {
        val snapshot = Json.parseToJsonElement(File(contract, "examples/v1/cockpit-feed-v3.json").readText()).jsonObject
        val barFeed = snapshot.getValue("bar_feed").jsonObject
        val feed = barFeed.getValue("feed").jsonObject
        val sections = (feed.getValue("sections") as JsonArray).map { section ->
            val s = section.jsonObject
            if (s["id"] != JsonPrimitive("docket")) section else JsonObject(s + ("agents" to JsonObject(s.getValue("agents").jsonObject - "in_progress")))
        }
        val line = JsonObject(snapshot + ("bar_feed" to JsonObject(barFeed + ("feed" to JsonObject(feed + ("sections" to JsonArray(sections))))))).toString()
        assertNull((Screen.LinkLost.after(LinkEvent.Line(line)) as Screen.Readings).feed!!.docket!!.counts)
    }

    @Test
    fun aStaleDocketKeepsItsLastCountsAndOneNeverReadHasNone() {
        val stale = withFeedV3("docket-stale.json").feed!!.docket!!
        assertEquals("github unreachable", stale.error)
        assertEquals(Instant.parse("2026-12-07T17:35:00Z"), stale.staleSince)
        assertEquals(9, stale.counts!!.yours.total)

        val down = withFeedV3("daemon-down.json").feed!!
        assertEquals(Docket(counts = null, error = "daemon down"), down.docket)
        assertEquals(null, down.sections.single { it.id == "ci" }.green)

        val longest = withFeedV3("docket-longest.json").feed!!.docket!!.counts!!
        assertEquals(29997, longest.yours.total)
        assertEquals(19998, longest.agents.total)
    }

    /** The v3 Snapshot example with its CI section's [member] set to [value], as the app reads its CI section. */
    private fun ciWith(member: String, value: String): Section {
        val snapshot = Json.parseToJsonElement(File(contract, "examples/v1/cockpit-feed-v3.json").readText()).jsonObject
        val barFeed = snapshot.getValue("bar_feed").jsonObject
        val feed = barFeed.getValue("feed").jsonObject
        val sections = (feed.getValue("sections") as JsonArray).map { section ->
            if ((section.jsonObject["id"] as? JsonPrimitive)?.content != "ci") section else JsonObject(section.jsonObject + (member to Json.parseToJsonElement(value)))
        }
        val line = JsonObject(snapshot + ("bar_feed" to JsonObject(barFeed + ("feed" to JsonObject(feed + ("sections" to JsonArray(sections))))))).toString()
        return (Screen.LinkLost.after(LinkEvent.Line(line)) as Screen.Readings).feed!!.sections.single { it.id == "ci" }
    }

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

        val green = withFeedV3("ci-all-green.json").feed!!.sections.single { it.id == "ci" }
        assertEquals(Jobs(queued = 0, running = 0), green.jobs)
        assertEquals(Runners(busy = 0, idle = 7, total = 7), green.runners)
        val down = withFeedV3("daemon-down.json").feed!!.sections.single { it.id == "ci" }
        assertEquals(null to null, down.jobs to down.runners)
        val v2 = readings("v1/cockpit-feed.json").feed!!.sections.single { it.id == "ci" }
        assertEquals(null to null, v2.jobs to v2.runners)
    }

    @Test
    fun aDocketWithCountsItCannotReadHasNoneAndAV2FeedHasNoDocket() {
        val snapshot = Json.parseToJsonElement(File(contract, "examples/v1/cockpit-feed-v3.json").readText()).jsonObject
        val barFeed = snapshot.getValue("bar_feed").jsonObject
        val feed = barFeed.getValue("feed").jsonObject
        // A count below 0 is no count: the Docket keeps none rather than show a wrong one.
        val sections = (feed.getValue("sections") as JsonArray).map { section ->
            if ((section.jsonObject["id"] as? JsonPrimitive)?.content != "docket") section else JsonObject(section.jsonObject + ("parked" to JsonPrimitive(-1)))
        }
        val line = JsonObject(snapshot + ("bar_feed" to JsonObject(barFeed + ("feed" to JsonObject(feed + ("sections" to JsonArray(sections))))))).toString()
        assertEquals(Docket(counts = null), (Screen.LinkLost.after(LinkEvent.Line(line)) as Screen.Readings).feed!!.docket)

        val v2 = readings("v1/cockpit-feed.json").feed!!
        assertNull(v2.docket)
        assertEquals(listOf<Int?>(null), v2.sections.filter { it.id == "ci" }.map { it.green })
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
