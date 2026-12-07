package dev.cptdawn.cockpit

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.test.junit4.createComposeRule
import dev.cptdawn.cockpit.panel.LayoutAudit
import dev.cptdawn.cockpit.panel.LocalAudit
import dev.cptdawn.cockpit.panel.STANDBY_FPS
import dev.cptdawn.cockpit.panel.StandbyView
import dev.cptdawn.cockpit.panel.rememberMotion
import java.io.File
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Standby shows the clock, the glances and the alerts, each whole, and nothing else. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-mdpi")
class StandbyViewTest {
    @get:Rule
    val compose = createComposeRule()

    private val contract = File(System.getProperty("cockpit.contract") ?: "../../contract")

    private fun readings(path: String) =
        Screen.LinkLost.after(LinkEvent.Line(File(contract, "examples/$path").readText())) as Screen.Readings

    /** Lays [readings] out in Standby and returns every text it shows, after checking each fits. */
    private fun shown(readings: Screen.Readings): List<String> = laidOut(readings).texts()

    /** Lays [readings] out in Standby and returns its audit, after checking each text fits. */
    private fun laidOut(readings: Screen.Readings): LayoutAudit {
        val audit = LayoutAudit()
        val telemetry = Telemetry().apply { heard(readings, nanos = 0) }
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalAudit provides audit) { StandbyView(readings, telemetry, zone = ZoneOffset.UTC) }
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertEquals(emptyList<String>(), audit.problems())
        return audit
    }

    @Test
    fun showsTheClockTheGlancesAndAllClearWhenThePcIsLocked() {
        val texts = shown(readings("v1/standby.json"))
        val expected = listOf(
            // The clock and date in the PC's zone (+05:30).
            "23:30", "Sunday 6 December 2026",
            // Why the CockPit stands by.
            "STANDBY", "PC LOCKED",
            // Every glance by what it watches, with its text.
            "CLAUDE", "32%", "AGY", "99%", "FACTORY", "2 working", "CI", "1 failing", "LAB", "3/3", "󰦉", "0", "󰆼", "4",
            // The alerts: the feed's two critical items.
            "agy 99%", "CI runners 9/10 busy",
        )
        assertEquals(emptyList<String>(), expected.filterNot { it in texts })
        // The instruments, the track and the feed's rows stay on the full view.
        assertEquals(emptyList<String>(), listOf("4 CORES", "Song A", "runners").filter { it in texts })
        // The clock shows no seconds.
        assertEquals(emptyList<String>(), texts.filter { it.matches(Regex(""":\d\d|\d\d:\d\d:\d\d""")) })
    }

    @Test
    fun showsTheCockpitFeedV2sGlancesAndAlertsWhenThePcIsLocked() {
        val texts = shown(readings("v1/cockpit-feed.json").copy(presence = Presence.LOCKED))
        val expected = listOf(
            "STANDBY", "PC LOCKED",
            // One glance per section, by what it watches, with its text.
            "SYSTEMS", "1 down", "LEADS", "3 running", "QUEUE", "2 waiting", "HARNESSES", "81%", "HOST", "62%", "LAB", "2/4", "CI", "1 red",
            // The alerts: the feed's two critical rows.
            "Systems docker down", "CI OWNER/REPO red",
        )
        assertEquals(emptyList<String>(), expected.filterNot { it in texts })
        // The feed's rows stay on the full view.
        assertEquals(emptyList<String>(), listOf("docker", "3/4 up", "claude 5h", "OWNER/REPO").filter { it in texts })
    }

    @Test
    fun saysIdleWhenThePcIsIdle() {
        val texts = shown(readings("v1/standby.json").copy(presence = Presence.IDLE))
        assertTrue("PC IDLE" in texts)
    }

    @Test
    fun manyGlancesAndAlertsStillFit() {
        val base = readings("v1/standby.json")
        val chips = List(11) { Chip("watcher-$it", "󰈩", "${it * 11} leads", Tone.entries[it % Tone.entries.size]) }
        val alerts = listOf(
            Alert(Tone.WARN, "CPU 96 °C"), Alert(Tone.CRITICAL, "agy weekly 99 %"), Alert(Tone.WARN, "Tablet 46 °C"),
            Alert(Tone.WARN, "RAM 1.3 GB"), Alert(Tone.CRITICAL, "GPU 91 °C"), Alert(Tone.WARN, "Disk / 93 % full"),
        )
        val texts = shown(base.copy(feed = base.feed!!.copy(stale = true, chips = chips), alerts = alerts))
        assertEquals(emptyList<String>(), alerts.map { it.text }.filterNot { it in texts })
        assertTrue("a stale feed says so", texts.any { "STALE" in it })
    }

    @Test
    fun alertsPastStandbysRoomTakeTurnsWithAMarkerAndNoneIsOnlyCounted() {
        val base = readings("v1/standby.json")
        val alerts = List(40) { Alert(Tone.CRITICAL, "agy weekly 99% on a very long and winding label number $it", "a$it") }
        val texts = shown(base.copy(alerts = alerts))
        assertTrue("the first page shows its marker: ${texts.filter { "/" in it }}", texts.any { it.matches(Regex("1/[2-9][0-9]?")) })
        assertTrue("the first alert shows on the first page", alerts[0].text in texts)
        assertTrue(texts.none { it.startsWith("+") && it.endsWith(" more") })
    }

    @Test
    fun withoutAFeedThereAreNoGlancesAndTheRestShows() {
        val texts = shown(readings("v1/standby.json").copy(feed = null, alerts = emptyList()))
        assertTrue("23:30" in texts)
        assertTrue("ALL CLEAR" in texts)
    }

    @Test
    fun standbyMotionStepsAtMostThirtyTimesASecond() {
        val telemetry = Telemetry()
        var frames = 0
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val motion = rememberMotion(telemetry, maxFps = STANDBY_FPS)
            // Reading the frame time here recomposes on each step of the loop.
            motion.frame()
            SideEffect { frames++ }
        }
        compose.mainClock.advanceTimeBy(100)
        val before = frames
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(30, STANDBY_FPS)
        assertTrue("drew ${frames - before} frames in a second", frames - before in 25..31)
    }

    @Test
    fun aTabletAlertShowsInStandbyToo() {
        val base = readings("v1/standby.json").copy(alerts = emptyList())
        val texts = shown(base.withTablet(listOf(Alert(Tone.CRITICAL, "Tablet battery overheating", "tablet:battery-health"))) as Screen.Readings)
        assertTrue("Tablet battery overheating" in texts)
        assertTrue("ALL CLEAR" !in texts)
    }

    @Test
    fun theLabGlanceSpacesItsIconNumberPairsEvenly() {
        val base = readings("v1/standby.json")
        val monitor = "\uDB82\uDD89"
        val stack = "\uDB80\uDDBC"
        val feed = base.feed!!.let { feed -> feed.copy(chips = feed.chips.map { if (it.id == "lab") it.copy(text = "1/1 $monitor 0 $stack 3") else it }) }
        val audit = laidOut(base.copy(feed = feed))
        fun at(text: String) = audit.bounds(text) ?: error("'$text' is not shown")
        fun gap(left: String, right: String) = at(right).left - at(left).right
        // Between the pairs: from "1/1" to the monitor, and from its "0" to the stack.
        assertEquals(gap("1/1", monitor), gap("0", stack), 0.5f)
        // Inside a pair: each icon stands clear of its number, the same way.
        assertEquals(gap(monitor, "0"), gap(stack, "3"), 0.5f)
        assertTrue("an icon touches its number: ${gap(monitor, "0")}", gap(monitor, "0") >= 3f)
        assertTrue("the pairs stand apart more than an icon from its number", gap("1/1", monitor) > gap(monitor, "0") + 2f)
    }
}
