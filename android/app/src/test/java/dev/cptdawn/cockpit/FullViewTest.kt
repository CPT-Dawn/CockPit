package dev.cptdawn.cockpit

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import dev.cptdawn.cockpit.panel.FullView
import dev.cptdawn.cockpit.panel.LayoutAudit
import dev.cptdawn.cockpit.panel.LocalAudit
import dev.cptdawn.cockpit.panel.PAGE_SECONDS
import dev.cptdawn.cockpit.panel.feedColumns
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The full view lays out every reading whole: none cut short, none outside its panel or the screen. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-mdpi")
class FullViewTest {
    @get:Rule
    val compose = createComposeRule()

    private val contract = File(System.getProperty("cockpit.contract") ?: "../../contract")

    private fun readings(path: String) =
        Screen.LinkLost.after(LinkEvent.Line(File(contract, "examples/$path").readText())) as Screen.Readings

    /** Lays [readings] out in the full view and returns every text it shows, after checking each fits. */
    private fun shown(readings: Screen.Readings): List<String> = laidOut(readings).texts()

    /** Lays [readings] out in the full view and returns its audit, after checking each text fits. */
    private fun laidOut(readings: Screen.Readings): LayoutAudit {
        val audit = LayoutAudit()
        val telemetry = Telemetry().apply { heard(readings, nanos = 0) }
        // The panel's frame loop never ends, so the test clock moves only when told.
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalAudit provides audit) { FullView(readings, telemetry, zone = ZoneOffset.UTC) }
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertEquals(emptyList<String>(), audit.problems())
        return audit
    }

    /** Lays [readings] out at each of [turns] page turns on the Host's clock, checking each fits, and returns what each shows. */
    private fun shownOverTurns(readings: Screen.Readings, turns: Int): List<List<String>> {
        val audit = LayoutAudit()
        val telemetry = Telemetry().apply { heard(readings, nanos = 0) }
        val now = mutableStateOf(readings)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalAudit provides audit) { FullView(now.value, telemetry, zone = ZoneOffset.UTC) }
        }
        val start = readings.time.epochSecond - Math.floorMod(readings.time.epochSecond, PAGE_SECONDS)
        return List(turns) { turn ->
            now.value = readings.copy(time = Instant.ofEpochSecond(start + turn * PAGE_SECONDS))
            compose.mainClock.advanceTimeBy(1_000)
            compose.waitForIdle()
            assertEquals("turn $turn", emptyList<String>(), audit.problems())
            audit.texts()
        }
    }

    @Test
    fun everyReadingOfAFullSnapshotShowsWhole() {
        val texts = shown(readings("v1/full.json"))
        val expected = listOf(
            // The clock and date in the PC's zone (+05:30), and the uptime.
            "23:30", ":01", "Sunday 6 December 2026", "8 h 46 min",
            // The reactor: load, core count, temperature.
            "38%", "4 CORES", "72 °C",
            // The GPU: load, temperature, VRAM.
            "23%", "52 °C", "2.0 / 8.0 GiB",
            // Memory: the share in use, used, available and the total.
            "62%", "19.3 GiB", "11.7 GiB", "31.1 GIB TOTAL",
            // Network down and up; disk read and write in total.
            "2.0 MB/s", "300 kB/s", "1.0 MB/s",
            // The track.
            "NOW PLAYING", "Song A", "Artist One, Artist Two  ·  Album A",
            // The alerts: the feed's two critical items.
            "agy 99%", "CI runners 9/10 busy", "2 ACTIVE",
            // The bar feed: every section and row.
            "CLAUDE", "5h", "3%", "weekly", "32%", "FACTORY", "lead-a", "waiting: ci OWNER/REPO#1198", "lead-b", "working", "queue", "empty", "CI", "runners", "9/10 busy",
        )
        assertEquals(emptyList<String>(), expected.filterNot { it in texts })
        // The disks show their totals only, no row per disk.
        val mounts = readings("v1/full.json").disks.orEmpty().map { it.mountPoint }
        assertEquals(emptyList<String>(), mounts.filter { it in texts })
    }

    @Test
    fun theCockpitFeedV2ShowsEverySectionAndRowWhole() {
        val texts = shown(readings("v1/cockpit-feed.json"))
        val expected = listOf(
            // The alerts: the feed's two critical rows.
            "Systems docker down", "CI OWNER/REPO red",
            // Every section and row of the v2 feed, in its order.
            "SYSTEMS", "docker", "down", "stacks", "3/4 up",
            "LEADS", "running", "3", "waiting on owner", "1", "idle", "0",
            "QUEUE", "waiting", "2", "oldest", "14m",
            "HARNESSES", "claude 5h", "3%", "claude weekly", "32%", "codex 5h", "81%", "codex weekly", "40%", "agy 5h", "10%", "agy weekly", "55%",
            "HOST", "memory", "19.3/31 GiB", "room", "6.2 GiB", "cpu", "38%",
            "LAB", "slots", "2/4 active", "phones", "1/2 ready", "stacks memory", "4.1 GiB",
            "CI", "OWNER/REPO", "red", "OWNER/OTHER-REPO", "green",
        )
        assertEquals(emptyList<String>(), expected.filterNot { it in texts })
    }

    @Test
    fun everyCockpitFeedV2FormAtItsLongestShowsWhole() {
        // The schema's longest error, under each of its section titles, stale too; and every meter label it allows.
        val error = "vps runners unreachable"
        val stale = Instant.parse("2026-12-06T17:50:00Z")
        val harnesses = listOf("claude", "codex", "agy").flatMap { h -> listOf("5h", "weekly").map { w -> Row.Meter("$h $w", 1.0, "100%", Tone.CRITICAL, Instant.parse("2026-12-13T11:00:00Z")) } }
        val sections = listOf(
            Section("Systems", listOf(Row.Text("vps runners", "unknown", Tone.MUTED), Row.Meter("stacks", 0.5, "12/24 up", Tone.WARN, until = null)), error = error, staleSince = stale),
            Section("Leads", listOf(Row.Text("waiting on owner", "12", Tone.WARN)), error = error, staleSince = stale),
            Section("Queue", listOf(Row.Text("oldest", "23h 59m", Tone.WARN)), error = error, staleSince = stale),
            Section("Harnesses", harnesses, error = error, staleSince = stale),
            Section("Host", listOf(Row.Meter("memory", 0.99, "123.4/128.0 GiB", Tone.CRITICAL, until = null), Row.Text("room", "-12.5 GiB", Tone.CRITICAL), Row.Meter("cpu", 1.0, "100%", Tone.CRITICAL, until = null)), error = error, staleSince = stale),
            Section("Lab", listOf(Row.Meter("slots", 1.0, "12/12 active", Tone.BUSY, until = null), Row.Text("phones", "12/12 ready", Tone.OK), Row.Text("stacks memory", "123.4 GiB", Tone.OK)), error = error, staleSince = stale),
            Section("CI", listOf(Row.Text("OWNER/REPO-WITH-A-LONG-NAME", "unknown", Tone.MUTED)), error = error, staleSince = stale),
        )
        val turns = shownOverTurns(readings("v1/cockpit-feed.json").copy(feed = BarFeed(stale = true, chips = emptyList(), sections = sections)), 3)
        val labels = harnesses.map { it.label } + listOf("stacks", "memory", "cpu", "slots", "stacks memory", "waiting on owner")
        assertEquals(emptyList<String>(), labels.filterNot { label -> turns.any { label in it } })
    }

    @Test
    fun aBusyPcWithTwentyFourCoresManyDisksAlertsAndALongFeedStillFits() {
        val base = readings("v1/full.json")
        val until = base.time.plusSeconds(2 * 3_600 + 35 * 60)
        fun meter(label: String, value: Double, text: String, tone: Tone = Tone.OK) = Row.Meter(label, value, text, tone, until)
        fun text(label: String, text: String, tone: Tone = Tone.BUSY) = Row.Text(label, text, tone)
        val feed = BarFeed(
            stale = true,
            chips = emptyList(),
            sections = listOf(
                Section("Claude", listOf(meter("5h", 0.29, "29%"), meter("weekly", 0.36, "36%"))),
                Section("Codex", listOf(meter("5h", 0.67, "67%"), meter("weekly", 0.35, "35%"), text("plan", "plus", Tone.MUTED), text("reset credits", "none", Tone.MUTED))),
                Section(
                    "agy",
                    listOf(
                        text("Gemini Models", "5h 0% · weekly 0%", Tone.MUTED), meter("5h", 0.0, "0%"), meter("weekly", 0.0, "0%"),
                        text("Claude and GPT models", "5h 85% · weekly 99%", Tone.MUTED), meter("5h", 0.85, "85%", Tone.WARN), meter("weekly", 0.99, "99%", Tone.CRITICAL),
                    ),
                    staleSince = base.time,
                ),
                Section("Factory", List(12) { text(if (it < 3) "batch1$it" else "wait", "lead-batch1$it on ci OWNER/REPOSITORY#12$it", Tone.MUTED) }),
                Section("Lab", List(12) { text("phone slot $it (QPBY)", "leased to factory-sweep2-t11$it") }),
                Section("CI", listOf(meter("runners", 0.4, "4/10 busy, 1 offline, 5 missing", Tone.WARN)) + List(7) { text("REPOSITORY#12$it", "pending") }),
            ),
        )
        val busy = base.copy(
            cpuLoadPercent = 100.0,
            coreLoadPercent = List(24) { (it * 37 % 101).toDouble() },
            cpuTemperatureCelsius = 96.0,
            gpu = Gpu(100.0, 8_000_000_000, 8_585_740_288, 91.0),
            ram = Ram(33_347_502_080, 32_000_000_000, 1_300_000_000),
            network = Network(940_000_000.0, 2_100_000_000.0),
            disks = List(7) { Disk("archive-$it", 1_000_000_000_000, 920_000_000_000, 80_000_000_000, 999_000_000.0, 2_100_000_000.0) },
            uptimeSeconds = 99 * 86_400 + 23 * 3_600,
            track = Track("Weightless (Ambient Transmissions Vol. 2)", listOf("Marconi Union", "Just Mustard"), "Weightless (Ambient Transmissions)", playing = false, positionMs = 4_861_000, lengthMs = 28_800_000),
            alerts = listOf(Alert(Tone.WARN, "CPU 96 °C"), Alert(Tone.CRITICAL, "agy weekly 99 %"), Alert(Tone.WARN, "Tablet 46 °C"), Alert(Tone.WARN, "RAM 1.3 GB")),
            feed = feed,
        )
        val turns = shownOverTurns(busy, 2)
        val texts = turns[0]
        assertTrue("the reactor counts every core: ${texts.filter { it.endsWith("CORES") }}", "24 CORES" in texts)
        assertTrue("the long track's bar: $texts", "1:21:01" in texts && "−6:38:59" in texts)
        // Seven disks at full tilt: their totals fit, and no disk takes a row of its own.
        assertTrue("the disk totals: ${texts.filter { "B/s" in it }}", "6.99 GB/s" in texts && "14.7 GB/s" in texts)
        assertTrue(turns.flatten().none { it.startsWith("archive-") || it.startsWith("+") })
    }

    @Test
    fun aRecordingShowsItsElapsedAndRemainingTimesBeneathTheTrack() {
        val base = readings("v1/full.json")
        // 1:01 into 3:35: 2:34 to go, with a true minus sign.
        val texts = shown(base.copy(track = base.track!!.copy(playing = false)))
        assertEquals(emptyList<String>(), listOf("PAUSED", "Song A", "1:01", "−2:34").filterNot { it in texts })
        assertTrue("the total is not shown: $texts", "LIVE" !in texts && "3:35" !in texts)
    }

    @Test
    fun aRecordingOfTenHoursOrMoreFitsItsTimes() {
        val base = readings("v1/full.json")
        val long = Track("The Long Haul", listOf("Night Crew"), null, playing = false, positionMs = 36_061_000, lengthMs = 40_000_000)
        val texts = shown(base.copy(track = long))
        assertEquals(emptyList<String>(), listOf("10:01:01", "−1:05:39").filterNot { it in texts })
    }

    @Test
    fun aLiveStreamPastTenHoursFitsItsTime() {
        val base = readings("v1/full.json")
        val live = Track("Night Radio", listOf("Night Radio"), null, playing = false, positionMs = 36_061_000)
        val texts = shown(base.copy(track = live))
        assertEquals(emptyList<String>(), listOf("10:01:01", "LIVE").filterNot { it in texts })
    }

    @Test
    fun aLiveStreamShowsLiveWithALongTitleAndNoLength() {
        val base = readings("v1/full.json")
        val live = Track("Night Radio: beats to relax and study to", listOf("Night Radio", "Many Hands"), "Live from the night shift", playing = true, positionMs = 5_423_000)
        val texts = shown(base.copy(track = live))
        assertTrue(texts.toString(), "LIVE" in texts)
        assertTrue("the elapsed time shows: $texts", texts.any { it.startsWith("1:30:") })
        assertTrue("no length is made up: $texts", texts.none { it == "0:00" || it == "3:35" })
    }

    @Test
    fun aPlayerWithoutAPositionShowsNoBar() {
        val base = readings("v1/full.json")
        val texts = shown(base.copy(track = base.track!!.copy(positionMs = null)))
        assertTrue(texts.toString(), "Song A" in texts && texts.none { it == "LIVE" || it == "3:35" || it.startsWith("1:0") })
    }

    @Test
    fun nothingPlayingShowsNoBar() {
        val texts = shown(readings("v1/full.json").copy(track = null))
        assertTrue(texts.toString(), "NOTHING PLAYING" in texts && texts.none { it == "LIVE" || it == "3:35" || it.startsWith("1:0") })
    }

    @Test
    fun theFeedSplitsIntoColumnsWhereTheTallestIsShortest() {
        fun section(title: String, rows: Int) = Section(title, List(rows) { Row.Text("r$it", "x", Tone.OK) })
        val sections = listOf(section("Claude", 2), section("Codex", 4), section("agy", 6), section("Factory", 12), section("Lab", 12), section("CI", 8))
        assertEquals(
            listOf(listOf("Claude", "Codex", "agy"), listOf("Factory"), listOf("Lab"), listOf("CI")),
            feedColumns(sections, 4).map { column -> column.blocks.map { it.section.title } },
        )
        assertEquals(listOf(listOf("Claude"), listOf("CI")), feedColumns(listOf(section("Claude", 2), section("CI", 1)), 4).map { column -> column.blocks.map { it.section.title } })
    }

    @Test
    fun aSectionTallerThanAColumnGoesOnInTheNext() {
        val lab = Section("Lab", List(17) { Row.Text("slot $it", "free", Tone.OK) })
        val columns = feedColumns(listOf(lab), 4)
        assertEquals(listOf(listOf(0 until 15), listOf(15 until 17)), columns.map { column -> column.blocks.map { it.first until it.first + it.rows.size } })
        assertEquals(listOf(false, true), columns.map { it.blocks.single().continued })
        assertEquals("a stale feed's first column gives a row to its notice", 0 until 14, feedColumns(listOf(lab), 4, stale = true)[0].blocks.single().let { it.first until it.first + it.rows.size })

        // Four columns hold 60 rows under a header each: a 57-row section shows whole.
        val long = Section("Lab", List(57) { Row.Text("slot $it", "free", Tone.OK) })
        val all = feedColumns(listOf(long), 4)
        assertEquals((0 until 57).toList(), all.flatMap { column -> column.blocks.flatMap { b -> b.rows.indices.map { b.first + it } } })
        assertEquals(listOf(1, 1, 1, 1), all.map { it.pages.size })
        // Past that, the last column shows the rest in pages, each giving a row to its marker: no row is lost.
        val over = feedColumns(listOf(Section("Lab", List(70) { Row.Text("slot $it", "free", Tone.OK) })), 4)
        assertEquals(listOf(listOf(15), listOf(15), listOf(15), listOf(14, 11)), over.map { column -> column.pages.map { page -> page.sumOf { it.rows.size } } })
        assertEquals((0 until 70).toList(), over.flatMap { column -> column.pages.flatten().flatMap { b -> b.rows.indices.map { b.first + it } } })
        // Each page of the last column goes on with the section under its header again.
        assertEquals(listOf(true, true), over.last().pages.map { it.first().continued })

        val base = readings("v1/full.json")
        val stale = Instant.parse("2026-12-06T17:05:00Z")
        val texts = shown(base.copy(feed = BarFeed(stale = false, chips = emptyList(), sections = listOf(lab, Section("CI", listOf(Row.Text("runners", "idle", Tone.OK)), staleSince = stale)))))
        assertEquals(emptyList<String>(), List(17) { "slot $it" }.filterNot { it in texts })
        assertEquals(emptyList<String>(), texts.filter { it.startsWith("+") })
        // The PC's zone is +05:30.
        assertTrue("a stale section says since when: ${texts.filter { "stale" in it }}", "stale since 22:35" in texts)
    }

    @Test
    fun manySmallSectionsFitTheirColumnsWithTheGapsBetweenThem() {
        // Eight one-row sections a column: sixteen rows and the seven gaps between them.
        val sections = List(32) { Section("S$it", listOf(Row.Text("row $it", "ok", Tone.OK))) }
        val turns = shownOverTurns(readings("v1/full.json").copy(feed = BarFeed(stale = false, chips = emptyList(), sections = sections)), 3)
        assertEquals(emptyList<String>(), List(32) { "row $it" }.filterNot { row -> turns.any { row in it } })
    }

    @Test
    fun aTabletAlertShowsBesideTheHostsAndNoneIsAllClear() {
        val base = readings("v1/full.json")
        val texts = shown(base.withTablet(listOf(Alert(Tone.WARN, "Tablet battery 47.0 °C", "tablet:battery-heat"))) as Screen.Readings)
        assertEquals(emptyList<String>(), listOf("agy 99%", "CI runners 9/10 busy", "Tablet battery 47.0 °C", "3 ACTIVE").filterNot { it in texts })
        assertTrue("ALL CLEAR" !in texts)
    }

    @Test
    fun withoutAlertsTheFullViewIsAllClear() {
        val texts = shown(readings("v1/full.json").copy(alerts = emptyList()))
        assertTrue("ALL CLEAR" in texts)
    }
    @Test
    fun alertsPastThePanelsTwoLinesTakeTurnsCriticalFirstAndEachShowsWhole() {
        val alerts = listOf(
            Alert(Tone.CRITICAL, "GPU 91 °C", "gpu"), Alert(Tone.CRITICAL, "agy weekly 99%", "a"), Alert(Tone.WARN, "CPU 92 °C", "cpu"),
            Alert(Tone.WARN, "RAM 1.3 GB free", "ram"), Alert(Tone.WARN, "Disk /home 93 % full", "d1"), Alert(Tone.WARN, "Disk /mnt/archive 97 % full", "d2"),
            Alert(Tone.WARN, "Tablet battery 47.0 °C", "t"), Alert(Tone.WARN, "Disk /boot 91 % full", "d3"),
        )
        val turns = shownOverTurns(readings("v1/full.json").copy(alerts = alerts), 4)
        // Critical first: both critical alerts are on the first page.
        assertTrue("GPU 91 °C" in turns[0] && "agy weekly 99%" in turns[0])
        assertEquals("every alert shows on some turn", emptyList<String>(), alerts.map { it.text }.filterNot { text -> turns.any { text in it } })
        assertTrue("a page marker says which page shows: ${turns[0]}", turns[0].any { it.startsWith("1/") })
        assertTrue(turns.flatten().none { it.startsWith("+") && it.endsWith(" more") })
    }

    @Test
    fun criticalAlertsPastTheRoomAllShowInTurnNoneOnlyCounted() {
        val alerts = List(9) { Alert(Tone.CRITICAL, "agy weekly 99% on a very long and winding label number $it", "a$it") }
        val turns = shownOverTurns(readings("v1/full.json").copy(alerts = alerts), 9)
        assertEquals(emptyList<String>(), alerts.map { it.text }.filterNot { text -> turns.any { text in it } })
        assertTrue(turns.flatten().none { it.startsWith("+") && it.endsWith(" more") })
    }

    @Test
    fun aSectionsPercentagesLineUpWhetherOrNotAResetTimeFollows() {
        val base = readings("v1/full.json")
        val at = base.time
        fun meter(label: String, text: String, resets: Long?) = Row.Meter(label, 0.2, text, Tone.OK, resets?.let { at.plusSeconds(it) })
        val feed = BarFeed(
            stale = false,
            chips = emptyList(),
            sections = listOf(
                // AGY's 5h window gives no reset time; its weekly one does.
                Section("agy", listOf(meter("5h", "7%", null), meter("weekly", "41%", 3 * 86_400L + 2 * 3_600))),
                // Reset times of different forms: hours, then days.
                Section("Claude", listOf(meter("5h", "4%", 2 * 3_600L + 14 * 60), meter("weekly", "36%", 86_400L + 16 * 3_600))),
            ),
        )
        val audit = laidOut(base.copy(feed = feed))
        fun right(text: String) = audit.bounds(text)?.right ?: error("'$text' is not shown")
        assertEquals("AGY's % column", right("41%"), right("7%"), 0.5f)
        assertEquals("Claude's % column", right("36%"), right("4%"), 0.5f)
    }

    @Test
    fun theCpuReadoutSitsInsideItsRingAtAnyLoad() {
        val base = readings("v1/full.json")
        val audit = LayoutAudit()
        val telemetry = Telemetry().apply { heard(base, nanos = 0) }
        val now = mutableStateOf(base)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalAudit provides audit) { FullView(now.value, telemetry, zone = ZoneOffset.UTC) }
        }
        for ((i, load) in listOf(0, 9, 23, 88, 100).withIndex()) {
            // A Snapshot at each load, heard as the tablet hears it, so the figure and the arcs drawn follow it too.
            val at = base.generatedAt.plusSeconds(2L * (i + 1))
            val next = base.copy(time = at, generatedAt = at, cpuLoadPercent = load.toDouble())
            telemetry.heard(next, nanos = compose.mainClock.currentTime * 1_000_000)
            now.value = next
            compose.mainClock.advanceTimeBy(3_000)
            compose.waitForIdle()
            assertEquals("the load drawn at $load %", load.toFloat(), telemetry.cpu.glide.value * 100, 0.5f)
            // Inside the free circle within the temperature arc: clear of the arc, the load arc and the core dots.
            assertEquals("at $load %", emptyList<String>(), audit.problems())
            assertEquals("at $load %", setOf("$load%", "LOAD", "72 °C"), audit.ringed().toSet())
            // As large as the GPU's readout beside it ("23%", "LOAD", "52 °C"): the ring makes room, the text never shrinks.
            for ((cpu, gpu) in listOf("$load%" to "23%", "LOAD" to "LOAD", "72 °C" to "52 °C")) {
                val mine = audit.bounds(cpu, ringed = true)!!
                val theirs = audit.bounds(gpu, ringed = false)!!
                assertTrue("'$cpu' at $load % stands ${mine.height} high, the GPU's '$gpu' ${theirs.height}", mine.height >= theirs.height - 0.5f)
                assertTrue("'$cpu' at $load % is ${mine.width} wide, the GPU's '$gpu' ${theirs.width}", mine.width >= theirs.width - 0.5f)
            }
        }
    }
}
