package dev.cptdawn.cockpit

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import dev.cptdawn.cockpit.panel.FullView
import dev.cptdawn.cockpit.panel.LayoutAudit
import dev.cptdawn.cockpit.panel.LocalAudit
import dev.cptdawn.cockpit.panel.PAGE_SECONDS
import dev.cptdawn.cockpit.panel.Area
import dev.cptdawn.cockpit.panel.Palette
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    /** Lays out each of [shown] in turn in one full view, checking each fits, and returns what [read] reads of each. */
    private fun <T> each(vararg shown: Screen.Readings, read: (LayoutAudit) -> T): List<T> {
        val audit = LayoutAudit()
        val telemetry = Telemetry().apply { heard(shown.first(), nanos = 0) }
        val now = mutableStateOf(shown.first())
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalAudit provides audit) { FullView(now.value, telemetry, zone = ZoneOffset.UTC) }
        }
        return shown.map { readings ->
            now.value = readings
            compose.mainClock.advanceTimeBy(1_000)
            compose.waitForIdle()
            assertEquals(emptyList<String>(), audit.problems())
            read(audit)
        }
    }

    /** Lays [readings] out at each of [turns] page turns on the Host's clock, checking each fits, and returns what each shows. */
    private fun shownOverTurns(readings: Screen.Readings, turns: Int): List<List<String>> = overTurns(readings, turns) { it.texts() }

    /** Lays [readings] out at each of [turns] page turns on the Host's clock, checking each fits, and returns what [read] reads of each. */
    private fun <T> overTurns(readings: Screen.Readings, turns: Int, read: (LayoutAudit) -> T): List<T> {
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
            read(audit)
        }
    }

    /** Layout E's panels, as spec #52 gives them in the 1280x800 design space. */
    private object E {
        val cpu = Area(14f, 14f, 336f, 340f)
        val gpu = Area(360f, 14f, 270f, 340f)
        val memory = Area(640f, 14f, 260f, 340f)
        val network = Area(910f, 14f, 356f, 165f)
        val disks = Area(910f, 189f, 356f, 165f)
        val docket = Area(14f, 364f, 470f, 284f)
        val harnesses = Area(494f, 364f, 250f, 284f)
        val factory = Area(754f, 364f, 250f, 284f)
        val ci = Area(1014f, 364f, 252f, 284f)
        val clock = Area(14f, 658f, 300f, 128f)
        val deck = Area(324f, 658f, 942f, 128f)
    }

    /** Whether [bounds] lie in [area], give or take the 2 px the frame orbits against burn-in. */
    private fun Area.holds(bounds: androidx.compose.ui.geometry.Rect) =
        bounds.left >= x - 2.5f && bounds.top >= y - 2.5f && bounds.right <= right + 2.5f && bounds.bottom <= bottom + 2.5f

    private fun assertIn(audit: LayoutAudit, text: String, area: Area) {
        val bounds = audit.bounds(text) ?: error("'$text' is not shown")
        assertTrue("'$text' at $bounds is not in $area", area.holds(bounds))
    }

    @Test
    fun eachFanBayShowsItsSpeedAndTheFanModeWholeAndAPcWithoutFanControlShowsNone() {
        val full = readings("v1/full.json")
        val bays = each(
            full,
            full.copy(fans = Fans(mode = FanMode.MAX, cpuRpm = 12_345, gpuRpm = null)),
            full.copy(fans = Fans(mode = null, cpuRpm = 2_650, gpuRpm = 2_900)),
            readings("v1/readings-missing.json"),
        ) { audit -> audit.texts().filter { it == "FAN" || it.endsWith("RPM") || it in listOf("AUTO", "MAX", "CUSTOM") }.sorted() }

        assertEquals(listOf("FAN", "2650 RPM", "AUTO", "FAN", "2900 RPM", "AUTO").sorted(), bays[0])
        assertEquals(listOf("FAN", "12345 RPM", "MAX", "FAN", "-- RPM", "MAX").sorted(), bays[1])
        assertEquals(listOf("FAN", "2650 RPM", "CUSTOM", "FAN", "2900 RPM", "CUSTOM").sorted(), bays[2])
        assertEquals(emptyList<String>(), bays[3])
    }

    @Test
    fun everyReadingOfAFullSnapshotShowsWhole() {
        val texts = shown(readings("v1/full.json"))
        val expected = listOf(
            // The clock and date in the PC's zone (+05:30), and the uptime.
            "23:30", "Sunday 6 December 2026", "8h 46m",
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
            // The Docket waits for the factory's counts.
            "DOCKET", "Waiting for the factory",
            // The bar feed: every section and row.
            "CLAUDE", "5h", "3%", "weekly", "32%", "FACTORY", "lead-a", "waiting: ci OWNER/REPO#1198", "lead-b", "working", "queue", "empty", "CI", "runners", "9/10 busy",
        )
        assertEquals(emptyList<String>(), expected.filterNot { it in texts })
        // No Alerts panel: the feed's two critical items light what they are about instead of being listed.
        assertEquals(emptyList<String>(), texts.filter { it in listOf("ALERTS", "2 ACTIVE", "agy 99%", "CI runners 9/10 busy", "ALL CLEAR") })
        // The disks show their totals only, no row per disk.
        val mounts = readings("v1/full.json").disks.orEmpty().map { it.mountPoint }
        assertEquals(emptyList<String>(), mounts.filter { it in texts })
        // Every graph spans 5 minutes, and says so.
        assertEquals(listOf("5 MIN", "5 MIN"), texts.filter { it.endsWith(" MIN") })
        // Nothing ticks each second: the clock has no seconds, and no duration shows days or seconds.
        assertEquals(emptyList<String>(), texts.filter { it.matches(Regex(""":\d\d|\d\d:\d\d:\d\d|.*\d+ ?d \d+.*|\d+ ?h \d+ ?min""")) })
    }

    @Test
    fun eachPanelSitsOnLayoutEsGrid() {
        val audit = laidOut(readings("v1/full.json"))
        assertIn(audit, "4 CORES", E.cpu)
        assertIn(audit, "52 °C", E.gpu)
        assertIn(audit, "31.1 GIB TOTAL", E.memory)
        assertIn(audit, "NETWORK", E.network)
        assertIn(audit, "DISKS", E.disks)
        assertIn(audit, "Waiting for the factory", E.docket)
        assertIn(audit, "CLAUDE", E.harnesses)
        assertIn(audit, "FACTORY", E.factory)
        assertIn(audit, "CI", E.ci)
        assertIn(audit, "23:30", E.clock)
        assertIn(audit, "NOW PLAYING", E.deck)
    }

    @Test
    fun theFactoryPanelStacksLeadsQueueLabAndSystemsAndTheHarnessesAndCiHaveTheirOwn() {
        val turns = overTurns(readings("v1/cockpit-feed.json"), 3) { audit -> listOf("LEADS", "QUEUE", "LAB", "SYSTEMS", "HOST", "HARNESSES", "CI").associateWith { audit.bounds(it) } }
        fun where(title: String) = turns.firstNotNullOfOrNull { it[title] } ?: error("'$title' is never shown")
        for (title in listOf("LEADS", "QUEUE", "LAB", "SYSTEMS", "HOST")) assertTrue("$title in Factory", E.factory.holds(where(title)))
        assertTrue(E.harnesses.holds(where("HARNESSES")))
        assertTrue(E.ci.holds(where("CI")))
        // In that order, page by page: each title on a later page, or lower on the same one.
        val order = listOf("LEADS", "QUEUE", "LAB", "SYSTEMS", "HOST").map { title -> turns.indexOfFirst { it[title] != null } to where(title).top }
        assertEquals(order.sortedWith(compareBy({ it.first }, { it.second })), order)
    }

    @Test
    fun theCockpitFeedV2ShowsEverySectionAndRowWhole() {
        val texts = shownOverTurns(readings("v1/cockpit-feed.json"), 3).flatten()
        val expected = listOf(
            // Every section and row of the v2 feed.
            "SYSTEMS", "docker", "down", "stacks", "3/4 up",
            "LEADS", "running", "3", "waiting on owner", "1", "idle", "0",
            "QUEUE", "waiting", "2", "oldest", "14m",
            "HARNESSES", "claude 5h", "3%", "claude weekly", "32%", "codex 5h", "81%", "codex weekly", "40%", "agy 5h", "10%", "agy weekly", "55%",
            "HOST", "memory", "19.3/31 GiB", "room", "6.2 GiB", "cpu", "38%",
            "LAB", "slots", "2/4 active", "phones", "1/2 ready", "stacks memory", "4.1 GiB",
            "CI", "OWNER/REPO", "red", "OWNER/OTHER-REPO", "green",
        )
        assertEquals(emptyList<String>(), expected.filterNot { it in texts })
        // Its two critical rows light rather than being listed.
        assertEquals(emptyList<String>(), texts.filter { it == "Systems docker down" || it == "CI OWNER/REPO red" })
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
        val turns = shownOverTurns(readings("v1/cockpit-feed.json").copy(feed = BarFeed(stale = true, chips = emptyList(), sections = sections)), 6)
        val labels = harnesses.map { it.label } + listOf("stacks", "memory", "cpu", "slots", "stacks memory", "waiting on owner")
        assertEquals(emptyList<String>(), labels.filterNot { label -> turns.any { label in it } })
    }

    @Test
    fun aBusyPcWithTwentyFourCoresManyDisksAlertsAndALongFeedStillFits() {
        val base = readings("v1/full.json")
        val until = base.time.plusSeconds(2 * 3_600 + 35 * 60)
        fun meter(label: String, value: Double, text: String, tone: Tone = Tone.OK) = Row.Meter(label, value, text, tone, until)
        fun text(label: String, text: String, tone: Tone = Tone.BUSY) = Row.Text(label, text, tone)
        // The cockpit feed at its busiest: every harness window near its limit, every factory section full, CI all red.
        val feed = BarFeed(
            stale = true,
            chips = emptyList(),
            sections = listOf(
                Section("Systems", listOf(Row.Text("docker", "down", Tone.CRITICAL), Row.Text("vps runners", "unreachable", Tone.CRITICAL), Row.Meter("stacks", 0.5, "12/24 up", Tone.WARN, until = null)), id = "systems"),
                Section("Leads", listOf(text("running", "12"), text("waiting on owner", "12", Tone.WARN), text("idle", "0", Tone.MUTED)), id = "leads"),
                Section("Queue", listOf(text("waiting", "128"), text("oldest", "23h 59m", Tone.WARN)), id = "queue"),
                Section("Harnesses", listOf("claude", "codex", "agy").flatMap { h -> listOf(meter("$h 5h", 0.99, "99%", Tone.CRITICAL), meter("$h weekly", 0.85, "85%", Tone.WARN)) }, staleSince = base.time, id = "harnesses"),
                Section("Host", listOf(Row.Meter("memory", 0.99, "123.4/128.0 GiB", Tone.CRITICAL, until = null), text("room", "-12.5 GiB", Tone.CRITICAL), Row.Meter("cpu", 1.0, "100%", Tone.CRITICAL, until = null)), id = "host"),
                Section("Lab", listOf(Row.Meter("slots", 1.0, "12/12 active", Tone.BUSY, until = null), text("phones", "12/12 ready", Tone.OK), text("stacks memory", "123.4 GiB", Tone.OK)), id = "lab"),
                Section("CI", List(20) { text("OWNER/REPOSITORY-$it", if (it % 3 == 0) "unknown" else "red", if (it % 3 == 0) Tone.MUTED else Tone.CRITICAL) }, id = "ci"),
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
            alerts = listOf(
                Alert(Tone.CRITICAL, "CPU 96 °C", "cpu"), Alert(Tone.CRITICAL, "GPU 91 °C", "gpu"), Alert(Tone.WARN, "RAM 1.3 GB", "ram"), Alert(Tone.WARN, "Disk archive-0 92 % full", "disk:archive-0"),
                Alert(Tone.CRITICAL, "Systems docker down", "feed:systems:docker"), Alert(Tone.CRITICAL, "Harnesses claude 5h 99%", "feed:harnesses:claude 5h"),
                Alert(Tone.CRITICAL, "CI OWNER/REPOSITORY-1 red", "feed:ci:OWNER/REPOSITORY-1"),
            ),
            feed = feed,
        )
        val turns = shownOverTurns(busy, 3)
        val texts = turns[0]
        // Every row of the long feed shows on some page.
        val rows = feed.sections.flatMap { section -> section.rows.map { it.label } }
        assertEquals(emptyList<String>(), rows.filterNot { label -> turns.any { label in it } })
        assertTrue("the reactor counts every core: ${texts.filter { it.endsWith("CORES") }}", "24 CORES" in texts)
        assertTrue("the long track's bar: $texts", "1:21:01" in texts && "−6:38:59" in texts)
        // Seven disks at full tilt: their totals fit, and no disk takes a row of its own.
        assertTrue("the disk totals: ${texts.filter { "B/s" in it }}", "6.99 GB/s" in texts && "14.7 GB/s" in texts)
        assertTrue(turns.flatten().none { it.startsWith("archive-") || it.startsWith("+") })
    }

    @Test
    fun theSoundDeckShowsWholeWithNothingPlayingAndWithTheLongestNames() {
        val full = readings("v1/full.json")
        val longest = "W".repeat(300)
        val track = Track(longest, listOf(longest, longest), longest, playing = true, positionMs = 1_000, lengthMs = 36_000_000)
        val decks = each(
            full,
            full.copy(track = null),
            full.copy(track = track, sound = Sound(Output(longest, volume = 1.0, muted = true), Mic(muted = false, recording = true), Camera(on = true, inUse = true))),
        ) { audit ->
            val texts = audit.shown().filter { shown -> shown.bounds?.let { E.deck.holds(it) } == true }.map { it.text }
            val speaker = audit.marks().filter { it.startsWith("speaker:") }
            assertTrue("the speaker icon lies in the deck", speaker.all { mark -> audit.markBounds(mark)?.let { E.deck.holds(it) } == true })
            val camera = audit.marks().filter { it.startsWith("camera:") }
            assertEquals("one camera switch, in the deck", 1, camera.count { mark -> audit.markBounds(mark)?.let { E.deck.holds(it) } == true })
            Triple(texts, speaker, audit)
        }

        val (playing, playingSpeaker, _) = decks[0]
        assertEquals(emptyList<String>(), listOf("NOW PLAYING", "Song A", "Headphones", "40%").filterNot { it in playing })
        assertEquals(listOf("speaker:on"), playingSpeaker)

        val (quiet, quietSpeaker, _) = decks[1]
        assertEquals(emptyList<String>(), listOf("NOTHING PLAYING", "Headphones", "40%").filterNot { it in quiet })
        assertEquals(listOf("speaker:on"), quietSpeaker)

        // The longest names are cut short on purpose, each to its room, and the Controls keep theirs.
        val (long, longSpeaker, audit) = decks[2]
        val cut = long.filter { it.startsWith("WWW") }
        assertEquals("the title, its byline and the output's name: $long", 3, cut.size)
        assertTrue(cut.toString(), cut.all { it.endsWith("…") && it.length < longest.length })
        assertTrue("100%" in long)
        assertTrue("the camera switch reads LIVE beside it: $long", "LIVE" in long && "ON" in decks[0].first)
        assertEquals(listOf("speaker:muted"), longSpeaker)
        val title = audit.bounds(cut.first())!!
        val icon = audit.markBounds("speaker:muted")!!
        assertTrue("the track keeps to its side of the divider: $title, $icon", title.right < icon.left)
        val name = audit.bounds(cut.last())!!
        val switch = audit.markBounds("camera:live")!!
        assertTrue("the output's name keeps clear of the camera switch: $name, $switch", name.right < switch.left)
    }

    @Test
    fun theMicSwitchReadsWholeAtTheDecksEndInEveryStateAndWithTheLongestNames() {
        val full = readings("v1/full.json")
        val longest = "W".repeat(300)
        val track = Track(longest, listOf(longest, longest), longest, playing = true, positionMs = 1_000, lengthMs = 36_000_000)
        val states = listOf(
            Mic(muted = false, recording = true) to "LIVE",
            // Muted while an app still records: OFF, crossed, in the red recording glow.
            Mic(muted = true, recording = true) to "OFF",
            Mic(muted = false, recording = false) to "ON",
            Mic(muted = true, recording = false) to "OFF",
        )
        val shown = each(
            *states.map { (mic, _) -> full.copy(sound = full.sound!!.copy(mic = mic, camera = null)) }.toTypedArray(),
            full.copy(track = track, sound = Sound(Output(longest, volume = 1.0, muted = true), Mic(muted = false, recording = true))),
            full.copy(sound = full.sound!!.copy(mic = null, camera = null)),
        ) { audit ->
            val inDeck = audit.shown().filter { it.bounds?.let { b -> E.deck.holds(b) } == true }.map { it.text }
            val marks = audit.marks().filter { it.startsWith("mic:") }
            Triple(inDeck, marks, marks.map { audit.markBounds(it) })
        }
        val looks = listOf("mic:live", "mic:off:live", "mic:on", "mic:off", "mic:live")
        for ((i, wanted) in (states.map { it.second } + "LIVE").withIndex()) {
            val (texts, marks, bounds) = shown[i]
            assertTrue("state $i reads $wanted whole in the deck: $texts", wanted in texts)
            assertEquals(listOf(looks[i]), marks)
            val icon = bounds.single()!!
            assertTrue("the switch lies in the deck: $icon", E.deck.holds(icon))
            // At the deck's end, right of the slider's readout.
            assertTrue("the switch sits at the deck's end: $icon", icon.left > E.deck.right - 90f)
        }
        val (none, noMarks, _) = shown[5]
        assertTrue("a PC without a mic gets no switch: $none", listOf("LIVE", "ON", "OFF").none { it in none } && noMarks.isEmpty())
    }

    /** [readings] with the mic quiet, so the only LIVE a test can find is the playback bar's. */
    private fun quietMic(readings: Screen.Readings) = readings.copy(sound = readings.sound!!.copy(mic = Mic(muted = false, recording = false)))

    @Test
    fun aRecordingShowsItsElapsedAndRemainingTimesBeneathTheTrack() {
        val base = quietMic(readings("v1/full.json"))
        // 1:01 into 3:35: 2:34 to go, with a true minus sign.
        val texts = shown(base.copy(track = base.track!!.copy(playing = false)))
        assertEquals(emptyList<String>(), listOf("PAUSED", "Song A", "1:01", "−2:34").filterNot { it in texts })
        assertTrue("the total is not shown: $texts", "LIVE" !in texts && "3:35" !in texts)
    }

    @Test
    fun aRecordingOfTenHoursOrMoreFitsItsTimes() {
        val base = quietMic(readings("v1/full.json"))
        val long = Track("The Long Haul", listOf("Night Crew"), null, playing = false, positionMs = 36_061_000, lengthMs = 40_000_000)
        val texts = shown(base.copy(track = long))
        assertEquals(emptyList<String>(), listOf("10:01:01", "−1:05:39").filterNot { it in texts })
    }

    @Test
    fun aLiveStreamPastTenHoursFitsItsTime() {
        val base = quietMic(readings("v1/full.json"))
        val live = Track("Night Radio", listOf("Night Radio"), null, playing = false, positionMs = 36_061_000)
        val texts = shown(base.copy(track = live))
        assertEquals(emptyList<String>(), listOf("10:01:01", "LIVE").filterNot { it in texts })
    }

    @Test
    fun aLiveStreamShowsLiveWithALongTitleAndNoLength() {
        val base = quietMic(readings("v1/full.json"))
        val live = Track("Night Radio: beats to relax and study to", listOf("Night Radio", "Many Hands"), "Live from the night shift", playing = true, positionMs = 5_423_000)
        val texts = shown(base.copy(track = live))
        assertTrue(texts.toString(), "LIVE" in texts)
        assertTrue("the elapsed time shows: $texts", texts.any { it.startsWith("1:30:") })
        assertTrue("no length is made up: $texts", texts.none { it == "0:00" || it == "3:35" })
    }

    @Test
    fun aPlayerWithoutAPositionShowsNoBar() {
        val base = quietMic(readings("v1/full.json"))
        val texts = shown(base.copy(track = base.track!!.copy(positionMs = null)))
        assertTrue(texts.toString(), "Song A" in texts && texts.none { it == "LIVE" || it == "3:35" || it.startsWith("1:0") })
    }

    @Test
    fun nothingPlayingShowsNoBar() {
        val texts = shown(quietMic(readings("v1/full.json")).copy(track = null))
        assertTrue(texts.toString(), "NOTHING PLAYING" in texts && texts.none { it == "LIVE" || it == "3:35" || it.startsWith("1:0") })
    }

    /** Every text the Docket's panel shows, with where it sits and its colour. */
    private fun docketTexts(audit: LayoutAudit): List<LayoutAudit.Shown> = audit.shown().filter { shown -> shown.bounds?.let { E.docket.holds(it) } == true }

    @Test
    fun aV2FeedLeavesTheDocketWaitingForTheFactory() {
        val audit = laidOut(readings("v1/cockpit-feed.json"))
        assertIn(audit, "Waiting for the factory", E.docket)
        assertEquals(emptyList<String>(), audit.texts().filter { it == "YOURS" || (it.endsWith("green") && it != "green") })
    }

    @Test
    fun theCockpitFeedV3ShowsTheDocketAndCiAsItsExceptionsAndTheGreenCount() {
        val turns = overTurns(readings("v1/cockpit-feed-v3.json"), 3) { it.shown() }
        val texts = turns.flatten().map { it.text }
        val expected = listOf(
            // The Docket: Yours and Agents' totals, their parts, today's counts, the busiest repos by name, and the Parked count.
            "DOCKET", "3 PARKED", "YOURS", "9", "4 triage", "2 build", "3 review", "2 opened · 5 closed", "TODAY",
            "AGENTS'", "8", "6 waiting", "2 in progress", "3 opened · 4 closed",
            "REPO", "OTHER-REPO", "THIRD-REPO",
            // CI: only its red and unknown repos, then the green ones as one quiet line.
            "CI", "OWNER/REPO", "red", "OWNER/OTHER-REPO", "unknown", "31 others green",
        )
        assertEquals(emptyList<String>(), expected.filterNot { it in texts })
        assertEquals(emptyList<String>(), texts.filter { it == "Waiting for the factory" || it == "HOST" || it == "green" })
        val first = turns.first()
        for (text in listOf("YOURS", "AGENTS'", "4 triage", "2 in progress", "REPO", "3 PARKED")) {
            assertTrue("'$text' sits in the Docket", first.any { it.text == text && it.bounds?.let { b -> E.docket.holds(b) } == true })
        }
        assertTrue("the green count sits in CI", turns.flatten().any { it.text == "31 others green" && it.bounds?.let { b -> E.ci.holds(b) } == true })
    }

    @Test
    fun theCockpitFeedV4ShowsNoLeadsAndADocketWithoutAgentsInProgress() {
        val turns = overTurns(readings("v1/cockpit-feed-v4.json"), 3) { it.shown() }
        val texts = turns.flatten().map { it.text }
        val expected = listOf(
            "DOCKET", "3 PARKED", "YOURS", "9", "4 triage", "2 build", "3 review", "2 opened · 5 closed", "TODAY",
            // Agents' are the waiting issues alone.
            "AGENTS'", "6", "6 waiting", "3 opened · 4 closed",
            "QUEUE", "LAB", "SYSTEMS", "CI", "OWNER/REPO", "31 others green",
        )
        assertEquals(emptyList<String>(), expected.filterNot { it in texts })
        assertEquals(emptyList<String>(), texts.filter { it == "LEADS" || it.endsWith("in progress") || it == "Waiting for the factory" })
        assertTrue("Agents' total sits in the Docket in cyan", turns.first().any { it.text == "6" && it.bounds?.let { b -> E.docket.holds(b) } == true && it.color.copy(alpha = 1f) == Palette.cyan })
    }

    @Test
    fun aV4DocketsSplitBarHasNoInProgressPart() {
        val audit = laidOut(readings("v1/cockpit-feed-v4.json"))
        assertTrue(audit.marks().toString(), "docket:bar:4,2,3:6" in audit.marks())
    }

    @Test
    fun aFeedWithoutLeadsStacksQueueWhereTheLeadsStoodWithNoGap() {
        val (v3, v4) = each(readings("v1/cockpit-feed-v3.json"), readings("v1/cockpit-feed-v4.json")) { audit -> listOf("LEADS", "QUEUE", "LAB", "SYSTEMS").associateWith { audit.bounds(it) } }
        assertEquals(null, v4["LEADS"])
        // Queue opens the Factory panel, where v3's Leads stood, and Lab and Systems follow it.
        assertEquals(v3.getValue("LEADS")!!.top, v4.getValue("QUEUE")!!.top, 1f)
        for (title in listOf("QUEUE", "LAB", "SYSTEMS")) assertTrue("$title in Factory", v4[title]?.let { E.factory.holds(it) } == true)
        assertTrue(v4.getValue("QUEUE")!!.top < v4.getValue("LAB")!!.top && v4.getValue("LAB")!!.top < v4.getValue("SYSTEMS")!!.top)
    }

    @Test
    fun everyV4ExampleLaysOutWhole() {
        val examples = listOf("full.json", "ci-all-green.json", "daemon-down.json", "docket-longest.json", "docket-stale.json")
        val shown = each(*examples.map(::withFeedV4).toTypedArray()) { audit -> docketTexts(audit).map { it.text } }
        // At its longest, the Docket still shows every count whole.
        assertEquals(emptyList<String>(), listOf("29997", "9999", "9999 waiting", "9999 PARKED").filterNot { it in shown[3] })
        assertEquals(emptyList<String>(), shown.flatten().filter { it.endsWith("in progress") })
    }

    @Test
    fun aRepoTileNamesItsOwnerOnlyWhenAnotherShownRepoSharesItsName() {
        val json = File(contract, "examples/v1/cockpit-feed-v3.json").readText()
        val shared = json.replace(""""repo": "OWNER/THIRD-REPO"""", """"repo": "ANOTHER-OWNER/repo"""")
        assertTrue(shared != json)
        val docket = docketTexts(laidOut(Screen.LinkLost.after(LinkEvent.Line(shared)) as Screen.Readings)).map { it.text }
        // GitHub's names ignore case, so REPO and repo are one name: both tiles name their owner.
        assertEquals(emptyList<String>(), listOf("OWNER/REPO", "ANOTHER-OWNER/repo", "OTHER-REPO").filterNot { it in docket })
        assertEquals(emptyList<String>(), docket.filter { it == "REPO" || it == "repo" || it == "OWNER/OTHER-REPO" })
    }

    @Test
    fun theDocketsSplitBarShowsEachPart() {
        val audit = laidOut(readings("v1/cockpit-feed-v3.json"))
        // Yours' triage, build and review, then Agents' waiting and in progress.
        assertTrue(audit.marks().toString(), "docket:bar:4,2,3:6,2" in audit.marks())
        assertTrue("the split bar sits in the Docket", E.docket.holds(audit.markBounds("docket:bar:4,2,3:6,2")!!))
    }

    @Test
    fun theBusiestReposStandAsTilesDownTheRestOfTheDocketEachFilledAsFarAsItsShare() {
        val audit = laidOut(readings("v1/cockpit-feed-v3.json"))
        val tiles = listOf("docket:repo:OWNER/REPO:4:5", "docket:repo:OWNER/OTHER-REPO:3:2", "docket:repo:OWNER/THIRD-REPO:2:1").map { audit.markBounds(it) ?: error("no $it in ${audit.marks()}") }
        // Each as wide as the panel inside its padding, one under another, the last at the panel's foot.
        for (tile in tiles) {
            assertTrue("$tile in the Docket", E.docket.holds(tile))
            assertEquals(E.docket.width - 2 * 14f, tile.width, 1f)
        }
        assertTrue("one under another: $tiles", tiles.zipWithNext().all { (a, b) -> b.top >= a.bottom })
        assertEquals("the tiles reach the panel's foot", E.docket.bottom - 10f, tiles.last().bottom, 4f)
        // The split bar stands over them, and their counts in two columns.
        assertTrue(audit.markBounds("docket:bar:4,2,3:6,2")!!.bottom <= tiles.first().top)
        val counts = docketTexts(audit).filter { shown -> tiles.any { it.contains(shown.bounds!!.center) } && shown.text.all(Char::isDigit) }
        assertEquals(listOf("4", "5", "3", "2", "2", "1"), counts.map { it.text })
        assertEquals("two columns: $counts", 2, counts.map { Math.round(it.bounds!!.right) }.distinct().size)
    }

    @Test
    fun aLoneBusyRepoKeepsATilesHeightRatherThanFillingThePanel() {
        val base = readings("v1/cockpit-feed-v3.json")
        val docket = base.feed!!.docket!!
        val lone = base.copy(feed = base.feed!!.copy(docket = docket.copy(counts = docket.counts!!.copy(repos = docket.counts!!.repos.take(1)))))
        val audit = laidOut(lone)
        assertEquals(1, audit.marks().count { it.startsWith("docket:repo:") })
        assertEquals(48f, audit.markBounds("docket:repo:OWNER/REPO:4:5")!!.height, 1f)
    }

    @Test
    fun aDocketAtItsLongestShowsWhole() {
        val docket = docketTexts(laidOut(withFeedV3("docket-longest.json"))).map { it.text }
        val name = { c: Char -> c + "W".repeat(99) }
        val expected = listOf(
            "29997", "19998", "9999 triage", "9999 build", "9999 review", "9999 waiting", "9999 in progress",
            "9999 opened · 9999 closed", "TODAY", "9999 PARKED", name('A'), name('B'), name('C'),
            // In the PC's zone, +05:30.
            "vps runners unreachable", "stale since 23:25",
        )
        assertEquals(emptyList<String>(), expected.filterNot { it in docket })
        // Each of the three repos shows its two counts.
        assertEquals(6, docket.count { it == "9999" })
    }

    @Test
    fun noTwoTextsOfTheDocketRunTogetherAtItsLongest() {
        val shown = docketTexts(laidOut(withFeedV3("docket-longest.json")))
        val touching = shown.flatMapIndexed { i, a ->
            // Lines may sit flush one over another; side by side they keep a gap wider than a space, so two never read as one.
            val room = a.bounds!!.let { androidx.compose.ui.geometry.Rect(it.left - 9.5f, it.top + 1f, it.right + 9.5f, it.bottom - 1f) }
            shown.drop(i + 1).filter { b -> room.overlaps(b.bounds!!) }.map { b -> a.text.take(12) + " / " + b.text.take(12) }
        }
        assertEquals(emptyList<String>(), touching)
    }

    @Test
    fun theCiPanelsLongestFormsShowWhole() {
        val turns = overTurns(withFeedV3("docket-longest.json"), 3) { it.texts() to it.marks() }
        val longest = turns.flatMap { it.first }
        val label = { c: Char -> "W".repeat(39) + "/" + c + "W".repeat(99) }
        assertEquals(emptyList<String>(), listOf(label('D'), "unknown", label('E'), "red", "9999 others green").filterNot { it in longest })
        // Its counts at their longest, on its first page: every runner busy, and a wait that keeps to four digits of hours.
        assertEquals(emptyList<String>(), listOf("RUNNERS", "9999/9999 busy", "QUEUED", "oldest", "9999h 59m", "RUNNING").filterNot { it in turns[0].first })
        assertTrue(turns[0].second.toString(), "ci:slots:9999:0:0" in turns[0].second)
    }

    /** Every text CI's panel shows, with where it sits and its colour. */
    private fun ciTexts(audit: LayoutAudit): List<LayoutAudit.Shown> = audit.shown().filter { shown -> shown.bounds?.let { E.ci.holds(it) } == true }

    @Test
    fun ciShowsItsRunnersAsSlotsAndItsJobsAsFiguresAboveItsRows() {
        // Eighty-three minutes and a half after the oldest queued job was queued.
        val audit = laidOut(readings("v1/cockpit-feed-v3.json").copy(time = Instant.parse("2026-12-07T18:31:30Z")))
        val ci = ciTexts(audit).map { it.text }
        assertEquals(emptyList<String>(), listOf("RUNNERS", "2/4 busy", "QUEUED", "3", "oldest", "1h 23m", "RUNNING", "2").filterNot { it in ci })
        // Two busy, one idle, one away.
        assertTrue(audit.marks().toString(), "ci:slots:2:1:1" in audit.marks())
        val slots = audit.markBounds("ci:slots:2:1:1")!!
        assertTrue("the slots sit in CI", E.ci.holds(slots))
        // Under the section's notes, over its rows.
        fun top(text: String) = ciTexts(audit).first { it.text == text }.bounds!!.top
        assertTrue(top("stale since 23:20") < top("RUNNERS") && top("RUNNERS") < slots.top && slots.top < top("QUEUED") && top("QUEUED") < top("OWNER/REPO"))
        // No count is an Alert: none is amber or red, though the panel is lit for its red repo.
        fun rgb(shown: LayoutAudit.Shown) = shown.color.copy(alpha = 1f)
        val counts = ciTexts(audit).filter { it.text in listOf("RUNNERS", "2/4 busy", "QUEUED", "3", "oldest", "RUNNING", "2") }
        assertEquals(emptyList<String>(), counts.filter { rgb(it) == Palette.amber || rgb(it) == Palette.crit }.map { it.text })
    }

    @Test
    fun ciWithoutCountsShowsNoneAndOneWithoutRunnersOnlyItsJobs() {
        val base = readings("v1/cockpit-feed-v3.json")
        fun ci(jobs: Jobs?, runners: Runners?) = base.copy(feed = BarFeed(stale = false, chips = emptyList(), sections = listOf(Section("CI", listOf(Row.Text("OWNER/REPO", "red", Tone.CRITICAL)), id = "ci", green = 3, jobs = jobs, runners = runners))))
        val (none, jobsOnly, idle) = each(ci(null, null), ci(Jobs(queued = 0, running = 1), null), ci(Jobs(queued = 0, running = 0), Runners(busy = 0, idle = 2, total = 2))) { audit -> ciTexts(audit).map { it.text } to audit.marks() }
        assertEquals(emptyList<String>(), none.first.filter { it in listOf("RUNNERS", "QUEUED", "RUNNING", "oldest") })
        assertEquals(emptyList<String>(), listOf("QUEUED", "0", "RUNNING", "1", "OWNER/REPO", "3 others green").filterNot { it in jobsOnly.first })
        // Nothing waits, so nothing is the oldest; and an owner without runners has no slots.
        assertEquals(emptyList<String>(), jobsOnly.first.filter { it == "RUNNERS" || it == "oldest" })
        assertEquals(emptyList<String>(), jobsOnly.second.filter { it.startsWith("ci:slots:") })
        assertTrue(idle.toString(), "0/2 busy" in idle.first && "ci:slots:0:2:0" in idle.second)
    }

    @Test
    fun ciWithMoreRedReposThanFitUnderItsCountsShowsEveryOneInTurn() {
        val base = readings("v1/cockpit-feed-v3.json")
        val red = List(14) { Row.Text("OWNER/REPO-$it", "red", Tone.CRITICAL) }
        val ci = Section("CI", red, id = "ci", green = 2, jobs = Jobs(queued = 8, running = 3, queuedSince = base.time.minusSeconds(630)), runners = Runners(busy = 3, idle = 2, total = 10))
        val turns = overTurns(base.copy(feed = BarFeed(stale = false, chips = emptyList(), sections = listOf(ci))), 3) { audit -> ciTexts(audit).map { it.text } }
        assertEquals(emptyList<String>(), (red.map { it.label } + "2 others green").filterNot { label -> turns.any { label in it } })
        // The counts open the section, so they show on its first page only.
        assertTrue(turns[0].toString(), "3/10 busy" in turns[0] && "0h 10m" in turns[0])
        assertTrue(turns[1].toString(), "RUNNERS" !in turns[1] && "continued" in turns[1])
    }

    @Test
    fun theHarnessesMetersStandTallWhileTheyFitOnePageAndCloseUpWhenTheyDoNot() {
        val base = readings("v1/cockpit-feed-v3.json")
        // Fourteen meters fit one page only a row each.
        val many = Section("Harnesses", List(14) { Row.Meter("harness $it", 0.5, "50%", Tone.OK, until = null) }, id = "harnesses")
        val (tall, close) = each(base, base.copy(feed = BarFeed(stale = false, chips = emptyList(), sections = listOf(many)))) { audit -> audit.shown() }
        fun tops(shown: List<LayoutAudit.Shown>, labels: List<String>) = labels.map { label -> shown.first { it.text == label }.bounds!!.top }
        // Two rows each: the label, value and reset time over the bar.
        val steps = tops(tall, listOf("claude 5h", "claude weekly", "codex 5h", "codex weekly", "agy 5h", "agy weekly")).zipWithNext { a, b -> b - a }
        assertEquals(List(5) { 34f }, steps.map { Math.round(it).toFloat() })
        // The value still stands at its row's end, in the Harnesses panel.
        assertTrue(E.harnesses.holds(tall.first { it.text == "81%" }.bounds!!))
        assertEquals(List(13) { 17f }, tops(close, List(14) { "harness $it" }).zipWithNext { a, b -> Math.round(b - a).toFloat() })
        assertEquals(emptyList<String>(), close.map { it.text }.filter { it == "1/2" })
    }

    @Test
    fun aCiThatCountsNoGreenRepoSaysSoToo() {
        val base = readings("v1/cockpit-feed-v3.json")
        fun ci(vararg rows: Row) = base.copy(feed = BarFeed(stale = false, chips = emptyList(), sections = listOf(Section("CI", rows.toList(), id = "ci", green = 0))))
        val (red, none) = each(ci(Row.Text("OWNER/REPO", "red", Tone.CRITICAL)), ci()) { it.texts() }
        assertTrue("one red, none green: $red", "none green" in red)
        assertTrue("nothing watched: $none", "no repos watched" in none)
    }

    @Test
    fun aSystemsSectionWithEverySystemUpSaysAllUpOnce() {
        val base = readings("v1/cockpit-feed-v3.json")
        fun systems(error: String? = null) = base.copy(feed = BarFeed(stale = false, chips = emptyList(), sections = listOf(Section("SYSTEMS", emptyList(), id = "systems", error = error))))
        val (up, down) = each(systems(), systems("daemon down")) { it.texts() }
        assertEquals("one all up line: $up", 1, up.count { it == "all up" })
        assertTrue("a section with an error says no such thing: $down", "all up" !in down)
    }

    @Test
    fun aCiWithNoRedOrUnknownRepoSaysAllAreGreen() {
        val green = shown(withFeedV3("ci-all-green.json"))
        assertTrue("all green: $green", "all 32 green" in green)
    }

    @Test
    fun aStaleDocketSaysWhyAndSinceWhenAndKeepsItsCounts() {
        val (texts, never) = each(withFeedV3("docket-stale.json"), withFeedV3("daemon-down.json")) { audit -> docketTexts(audit).map { it.text } }
        // In the PC's zone, +05:30.
        assertEquals(emptyList<String>(), listOf("github unreachable", "stale since 23:05", "9", "8", "4 triage").filterNot { it in texts })
        assertEquals(emptyList<String>(), listOf("daemon down", "No counts yet").filterNot { it in never })
        assertEquals(emptyList<String>(), never.filter { it == "YOURS" })
    }

    @Test
    fun theDocketNeverColoursItsCountsAmberOrRed() {
        val examples = listOf("full.json", "docket-longest.json", "docket-stale.json")
        val each = each(*examples.map(::withFeedV3).toTypedArray()) { docketTexts(it) }
        for ((example, shown) in examples.zip(each)) {
            val counts = shown.filter { it.text.any(Char::isDigit) && !it.text.startsWith("stale since") }
            assertTrue("$example: ${shown.map { it.text }}", counts.size >= 10)
            fun rgb(shown: LayoutAudit.Shown) = shown.color.copy(alpha = 1f)
            assertEquals(example, emptyList<String>(), counts.filter { rgb(it) == Palette.amber || rgb(it) == Palette.crit }.map { it.text })
            val (yours, agents) = if (example == "docket-longest.json") "29997" to "19998" else "9" to "8"
            assertEquals(example, Palette.mint, rgb(counts.first { it.text == yours }))
            assertEquals(example, Palette.cyan, rgb(counts.first { it.text == agents }))
        }
    }

    @Test
    fun aSectionTallerThanItsPanelShowsEveryRowInTurn() {
        val lab = Section("Lab", List(17) { Row.Text("slot $it", "free", Tone.OK) })
        val base = readings("v1/full.json")
        val stale = Instant.parse("2026-12-06T17:05:00Z")
        val turns = shownOverTurns(base.copy(feed = BarFeed(stale = false, chips = emptyList(), sections = listOf(lab, Section("CI", listOf(Row.Text("runners", "idle", Tone.OK)), staleSince = stale)))), 2)
        val texts = turns.flatten()
        assertEquals(emptyList<String>(), List(17) { "slot $it" }.filterNot { it in texts })
        assertTrue("a page marker says which page shows: ${turns[0]}", "1/2" in turns[0])
        assertEquals(emptyList<String>(), texts.filter { it.startsWith("+") })
        // The PC's zone is +05:30.
        assertTrue("a stale section says since when: ${texts.filter { "stale" in it }}", "stale since 22:35" in texts)
    }

    @Test
    fun aRowTooLongForItsPanelWrapsUnderItsLabelAndShowsWhole() {
        // GitHub allows a 39-character owner and a 100-character repository; W is the widest letter.
        val longest = "W".repeat(39) + "/" + "W".repeat(100)
        val feed = BarFeed(
            stale = true,
            chips = emptyList(),
            sections = listOf(
                Section("CI", listOf(Row.Text(longest, "unknown", Tone.MUTED), Row.Text("OWNER/REPO", "red", Tone.CRITICAL)) + List(6) { Row.Text("OWNER/REPOSITORY-$it", "red", Tone.CRITICAL) }, id = "ci"),
                // The bar feed's free text: a long label and a long value, and a long note under the title.
                Section("Lab", List(4) { Row.Text("phone slot $it (QPBY) on the far desk", "leased to factory-sweep2-t11$it for the long verify run", Tone.BUSY) }, note = "4 phones leased, 2 stacks up, one of them waiting for its migrations", id = "lab"),
            ),
        )
        val alerts = listOf(Alert(Tone.CRITICAL, "CI $longest unknown", "feed:ci:$longest"))
        val turns = overTurns(readings("v1/full.json").copy(feed = feed, alerts = alerts), 3) { it.texts() to it.marks() }
        val texts = turns.flatMap { it.first }
        val rows = feed.sections.flatMap { section -> section.rows.flatMap { listOf(it.label, it.text) } }
        assertEquals(emptyList<String>(), (rows + "4 phones leased, 2 stacks up, one of them waiting for its migrations").filterNot { it in texts })
        assertTrue("the long row glows: ${turns.flatMap { it.second }}", turns.any { "glow:row:ci/$longest:critical" in it.second })
    }

    @Test
    fun manySmallSectionsFitTheirColumnsWithTheGapsBetweenThem() {
        // Thirty-two one-row sections, all in the Factory panel: they page, a header, a row and a gap each.
        val sections = List(32) { Section("S$it", listOf(Row.Text("row $it", "ok", Tone.OK))) }
        val turns = shownOverTurns(readings("v1/full.json").copy(feed = BarFeed(stale = false, chips = emptyList(), sections = sections)), 8)
        assertEquals(emptyList<String>(), List(32) { "row $it" }.filterNot { row -> turns.any { row in it } })
    }

    @Test
    fun eachAlertLightsWhatItIsAboutInItsTone() {
        val base = readings("v1/cockpit-feed.json")
        val alerts = base.alerts + listOf(
            Alert(Tone.WARN, "CPU 92 °C", "cpu"), Alert(Tone.CRITICAL, "GPU 91 °C", "gpu"), Alert(Tone.WARN, "RAM 1.3 GiB free", "ram"),
            Alert(Tone.WARN, "Disk /home 93 % full", "disk:/home"), Alert(Tone.CRITICAL, "lab 4/4", "glance:lab"),
        )
        val readings = (base.copy(alerts = alerts).withTablet(listOf(Alert(Tone.WARN, "Tablet battery 47.0 °C", "tablet:battery-heat")))) as Screen.Readings
        val turns = overTurns(readings, 3) { it.marks() to it.texts() }
        val marks = turns.flatMap { it.first }.toSet()
        val expected = listOf(
            "glow:cpu:warn", "glow:gpu:critical", "glow:memory:warn", "glow:disks:warn", "glow:clock:warn",
            // The feed's critical rows light their rows, their sections and their panels; the Lab's glance its section and panel.
            "glow:factory:critical", "glow:section:systems:critical", "glow:row:systems/docker:critical", "glow:section:lab:critical",
            "glow:ci:critical", "glow:section:ci:critical", "glow:row:ci/OWNER/REPO:critical",
            "edge",
        )
        assertEquals(emptyList<String>(), expected.filterNot { it in marks })
        // Nothing else lights, and no Alert is written out.
        assertEquals(emptyList<String>(), marks.filter { it.startsWith("glow:") }.filterNot { it in expected })
        assertEquals(emptyList<String>(), turns.flatMap { it.second }.filter { text -> alerts.any { it.text == text } || text == "Tablet battery 47.0 °C" })
    }

    @Test
    fun theDeckGlowsInTheTracksColoursOnlyWhenTheHostSendsThem() {
        val base = readings("v1/full.json")
        val plain = base.copy(track = base.track!!.copy(colours = emptyList()))
        val (lit, unlit, again) = each(base, plain, base) { it.marks() }
        assertTrue("albumglow" in lit)
        assertFalse("albumglow" in unlit)
        assertTrue("albumglow" in again)
    }

    @Test
    fun warningsLightTheirPanelsButNeverTheScreenEdge() {
        val base = readings("v1/full.json")
        val warned = base.copy(alerts = listOf(Alert(Tone.WARN, "CPU 92 °C", "cpu"), Alert(Tone.WARN, "Disk /home 93 % full", "disk:/home")))
        val (marks, calm, again) = each(warned, base.copy(alerts = emptyList()), base) { it.marks() }
        assertEquals(listOf("glow:cpu:warn", "glow:disks:warn"), marks.filter { it.startsWith("glow:") }.sorted())
        assertFalse("edge" in marks)
        // Once nothing is called out, nothing glows; a critical Alert lights the edge again.
        assertEquals(emptyList<String>(), calm.filter { it.startsWith("glow:") || it == "edge" })
        assertTrue("edge" in again)
    }

    @Test
    fun aHarnessAlertLeavesItsPanelCalmWhileCiAndTheEdgeLight() {
        // full.json's Alerts: the agy glance (no section of its own) and the CI runners row, both critical.
        val marks = each(readings("v1/full.json")) { it.marks() }.single()
        // CI's frame, title and row light; the Harnesses panel's take no tone.
        assertEquals(setOf("glow:ci:critical", "glow:section:ci:critical", "glow:row:ci/runners:critical"), marks.filter { it.startsWith("glow:") }.toSet())
        assertTrue("edge" in marks)
    }

    @Test
    fun theTabletsBatterySitsBesideTheClockInItsToneWithItsChargingMark() {
        val base = readings("v1/full.json")
        val warm = base.withTablet(listOf(Alert(Tone.WARN, "Tablet battery 47.0 °C", "tablet:battery-heat")), TabletBattery(Tone.WARN, charging = true)) as Screen.Readings
        val fine = base.withTablet(emptyList(), TabletBattery(Tone.OK, charging = false)) as Screen.Readings
        val hot = base.withTablet(emptyList(), TabletBattery(Tone.CRITICAL, charging = false)) as Screen.Readings
        val seen = each(warm, fine, hot, base) { audit ->
            val icons = audit.marks().filter { it.startsWith("battery") }
            Triple(icons, icons.singleOrNull()?.let { audit.markBounds(it) }, audit.bounds("23:30"))
        }
        assertEquals(listOf(listOf("battery:warn:charging"), listOf("battery:ok"), listOf("battery:critical"), emptyList()), seen.map { it.first })
        val (_, icon, clock) = seen.first()
        assertTrue("the icon at $icon is in the clock's panel", E.clock.holds(icon!!))
        assertTrue("the icon at $icon is beside the clock at $clock", icon.left >= clock!!.right && icon.top < clock.bottom && icon.bottom > clock.top)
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
                // Reset times of different forms: under ten hours, then past a day.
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
            // The temperature's trace sits under it, inside the ring too (the audit checks every mark's ring).
            val trace = audit.markBounds("trace:cpu-temperature") ?: error("no CPU temperature trace at $load %")
            assertTrue("the trace at $load % starts at ${trace.top}, above the temperature's foot", trace.top >= audit.bounds("72 °C", ringed = true)!!.bottom - 0.5f)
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
