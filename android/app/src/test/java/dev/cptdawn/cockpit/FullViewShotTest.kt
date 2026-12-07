package dev.cptdawn.cockpit

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import dev.cptdawn.cockpit.panel.FullView
import java.io.File
import java.time.ZoneOffset
import kotlin.math.sin
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The full view as a picture, for the owner to look at: run with COCKPIT_SHOTS set to a folder
 * outside the repo, and it saves the view there after ten minutes of made-up Snapshots. Skipped
 * otherwise, so the gate never writes a file.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-mdpi")
class FullViewShotTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val contract = File(System.getProperty("cockpit.contract") ?: "../../contract")

    @Test
    fun theFullViewAsAPicture() {
        val folder = System.getenv("COCKPIT_SHOTS")
        assumeTrue("COCKPIT_SHOTS names no folder", !folder.isNullOrEmpty())
        val base = Screen.LinkLost.after(LinkEvent.Line(File(contract, "examples/v1/full.json").readText())) as Screen.Readings
        val telemetry = Telemetry()
        // Ten minutes of Snapshots two seconds apart, each reading wandering on its own slow wave.
        val count = 300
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
        compose.mainClock.autoAdvance = false
        compose.setContent { FullView(last, telemetry, zone = ZoneOffset.UTC) }
        compose.mainClock.advanceTimeBy(1_500)
        compose.waitForIdle()
        val name = System.getenv("COCKPIT_SHOT_NAME") ?: "full-view"
        // Drawn straight from the window: the frame loop never idles, so the test rule's own capture would wait forever.
        val view = compose.activity.window.decorView
        val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(picture))
        File(folder, "$name.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
