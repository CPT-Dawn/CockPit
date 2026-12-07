package dev.cptdawn.cockpit

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import dev.cptdawn.cockpit.panel.FullView
import dev.cptdawn.cockpit.panel.StandbyView
import java.io.File
import java.time.ZoneOffset
import kotlin.math.sin
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The views as pictures, for the owner to look at: run with COCKPIT_SHOTS set to a folder outside
 * the repo, and each saves its view there. Skipped otherwise, so the gate never writes a file.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-mdpi")
class FullViewShotTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val contract = File(System.getProperty("cockpit.contract") ?: "../../contract")

    private val folder: String? = System.getenv("COCKPIT_SHOTS")

    private fun readings(path: String) = Screen.LinkLost.after(LinkEvent.Line(File(contract, "examples/$path").readText())) as Screen.Readings

    /** Lays [content] out, lets it run a moment and saves the window as [name].png in the shots folder. */
    private fun save(name: String, content: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent(content)
        compose.mainClock.advanceTimeBy(1_500)
        compose.waitForIdle()
        // Drawn straight from the window: the frame loop never idles, so the test rule's own capture would wait forever.
        val view = compose.activity.window.decorView
        val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(picture))
        File(folder, "$name.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun theFullViewAsAPicture() {
        assumeTrue("COCKPIT_SHOTS names no folder", !folder.isNullOrEmpty())
        val base = readings("v1/full.json")
        val telemetry = Telemetry()
        // Five minutes of Snapshots two seconds apart, each reading wandering on its own slow wave.
        val count = 150
        var last = base
        for (i in 0 until count) {
            val t = i.toDouble()
            fun wave(period: Double, phase: Double = 0.0) = 0.5 + 0.5 * sin(t / period + phase)
            val at = base.generatedAt.minusSeconds(2L * (count - 1 - i))
            last = base.copy(
                generatedAt = at,
                time = at,
                cpuLoadPercent = 15 + 60 * wave(9.0) * wave(31.0, 1.0),
                coreLoadPercent = List(16) { c -> (10 + 80 * wave(5.0 + c, c.toDouble())).coerceIn(0.0, 100.0) },
                cpuTemperatureCelsius = 55 + 20 * wave(40.0),
                ram = base.ram?.let { it.copy(usedBytes = (it.totalBytes * (0.55 + 0.1 * wave(60.0))).toLong()) },
                gpu = base.gpu?.copy(loadPercent = 10 + 50 * wave(13.0, 2.0), temperatureCelsius = 45 + 15 * wave(50.0)),
                network = Network(4_000_000 * wave(7.0) * wave(23.0), 600_000 * wave(11.0, 1.0)),
                disks = base.disks?.mapIndexed { d, disk -> disk.copy(readBytesPerSecond = 30_000_000 * wave(6.0 + d, d.toDouble()) * wave(37.0), writeBytesPerSecond = 12_000_000 * wave(8.0 + d) * wave(29.0, 2.0)) },
            )
            telemetry.heard(last, nanos = -2_000_000_000L * (count - 1 - i))
        }
        save(System.getenv("COCKPIT_SHOT_NAME") ?: "full-view") { FullView(last, telemetry, zone = ZoneOffset.UTC) }
    }

    /** Right after a restart: one Snapshot heard, at the CPU load COCKPIT_SHOT_CPU names (23 % by default), with a feed row that has no reset time. */
    @Test
    fun theFullViewAfterARestart() {
        assumeTrue("COCKPIT_SHOTS names no folder", !folder.isNullOrEmpty())
        val base = readings("v1/full.json")
        val load = System.getenv("COCKPIT_SHOT_CPU")?.toDoubleOrNull() ?: 23.0
        val until = base.time.plusSeconds(2 * 3_600 + 35 * 60)
        val agy = Section(
            "agy",
            listOf(
                Row.Text("Claude and GPT models", "5h 0% · weekly 32%", Tone.MUTED),
                Row.Meter("5h", 0.0, "0%", Tone.OK, null),
                Row.Meter("weekly", 0.32, "32%", Tone.OK, until.plusSeconds(3 * 86_400)),
            ),
        )
        val readings = base.copy(cpuLoadPercent = load, feed = base.feed?.let { it.copy(sections = it.sections + agy) })
        // COCKPIT_SHOT_SAMPLES Snapshots heard since the restart, two seconds apart (one by default).
        val samples = System.getenv("COCKPIT_SHOT_SAMPLES")?.toIntOrNull() ?: 1
        val telemetry = Telemetry()
        var last = readings
        for (i in 0 until samples) {
            val at = readings.generatedAt.minusSeconds(2L * (samples - 1 - i))
            last = readings.copy(generatedAt = at, time = at, cpuTemperatureCelsius = 60.0 + 3 * (i % 2), gpu = readings.gpu?.copy(temperatureCelsius = 50.0 + 3 * (i % 2)))
            telemetry.heard(last, nanos = -2_000_000_000L * (samples - 1 - i))
        }
        val name = if (samples == 1) "restart-cpu-${load.toInt()}" else "restart-cpu-${load.toInt()}-samples-$samples"
        save(name) { FullView(last, telemetry, zone = ZoneOffset.UTC) }
    }

    /** The cockpit feed v2, with Alerts lighting what they are about and the tablet's battery warm on its cable. */
    @Test
    fun theFullViewWithAlertsAsGlows() {
        assumeTrue("COCKPIT_SHOTS names no folder", !folder.isNullOrEmpty())
        val base = readings("v1/cockpit-feed.json")
        val alerts = base.alerts + listOf(Alert(Tone.WARN, "CPU 92 °C", "cpu"), Alert(Tone.CRITICAL, "GPU 91 °C", "gpu"), Alert(Tone.WARN, "Disk /home 93 % full", "disk:/home"))
        val readings = base.copy(alerts = alerts).withTablet(emptyList(), TabletBattery(Tone.WARN, charging = true)) as Screen.Readings
        val telemetry = Telemetry().apply { heard(readings, nanos = 0) }
        save("full-view-glows") { FullView(readings, telemetry, zone = ZoneOffset.UTC) }
    }

    /**
     * The cockpit feed v3: the Docket and CI as its exceptions plus the green count. COCKPIT_SHOT_FEED
     * names another v3 example to show (such as docket-longest.json or docket-stale.json).
     */
    @Test
    fun theFullViewWithTheDocket() {
        assumeTrue("COCKPIT_SHOTS names no folder", !folder.isNullOrEmpty())
        val example = System.getenv("COCKPIT_SHOT_FEED")
        val snapshot = File(contract, "examples/v1/cockpit-feed-v3.json").readText()
        val line = if (example == null) {
            snapshot
        } else {
            val feed = File(contract, "examples/cockpit-feed-v3/$example").readText()
            val json = Json.parseToJsonElement(snapshot) as JsonObject
            val barFeed = JsonObject((json.getValue("bar_feed") as JsonObject) + ("feed" to Json.parseToJsonElement(feed)))
            JsonObject(json + ("bar_feed" to barFeed)).toString()
        }
        val readings = Screen.LinkLost.after(LinkEvent.Line(line)) as Screen.Readings
        val telemetry = Telemetry().apply { heard(readings, nanos = 0) }
        save("full-view-docket" + (example?.removeSuffix(".json")?.let { "-$it" } ?: "")) { FullView(readings, telemetry, zone = ZoneOffset.UTC) }
    }

    /** Standby with the Lab's glance as the factory sends it. */
    @Test
    fun standbyAsAPicture() {
        assumeTrue("COCKPIT_SHOTS names no folder", !folder.isNullOrEmpty())
        val base = readings("v1/standby.json")
        val readings = base.copy(feed = base.feed?.let { feed -> feed.copy(chips = feed.chips.map { if (it.id == "lab") it.copy(text = "1/1 \uDB82\uDD89 0 \uDB80\uDDBC 3") else it }) })
        val telemetry = Telemetry().apply { heard(readings, nanos = 0) }
        save("standby") { StandbyView(readings, telemetry, zone = ZoneOffset.UTC) }
    }
}
