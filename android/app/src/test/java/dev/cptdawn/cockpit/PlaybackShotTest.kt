package dev.cptdawn.cockpit

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import dev.cptdawn.cockpit.panel.FullView
import dev.cptdawn.cockpit.panel.Grid
import java.io.File
import java.time.ZoneOffset
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The playback bar as pictures, for the owner to look at: run with COCKPIT_SHOTS set to a folder
 * outside the repo, and it saves the full view and the media panel, enlarged, for a track playing,
 * paused and live. Skipped otherwise, so the gate never writes a file.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-mdpi")
class PlaybackShotTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val contract = File(System.getProperty("cockpit.contract") ?: "../../contract")

    private fun shoot(name: String, track: (Track) -> Track) {
        val folder = System.getenv("COCKPIT_SHOTS")
        assumeTrue("COCKPIT_SHOTS names no folder", !folder.isNullOrEmpty())
        val base = Screen.LinkLost.after(LinkEvent.Line(File(contract, "examples/v1/full.json").readText())) as Screen.Readings
        val readings = base.copy(track = track(base.track!!))
        val telemetry = Telemetry().apply { heard(readings, nanos = 0) }
        compose.mainClock.autoAdvance = false
        compose.setContent { FullView(readings, telemetry, zone = ZoneOffset.UTC) }
        compose.mainClock.advanceTimeBy(1_500)
        compose.waitForIdle()
        // Drawn straight from the window: the frame loop never idles, so the test rule's own capture would wait forever.
        val view = compose.activity.window.decorView
        val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(picture))
        File(folder, "playback-$name.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
        // The media panel, three times its size. The frame scales the design space to the screen.
        val scale = view.width / 1280f
        val area = Grid.playing
        val panel = Bitmap.createBitmap(picture, (area.x * scale).toInt(), (area.y * scale).toInt(), (area.width * scale).toInt(), (area.height * scale).toInt())
        val large = Bitmap.createScaledBitmap(panel, panel.width * 3, panel.height * 3, true)
        File(folder, "playback-$name-panel.png").outputStream().use { large.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun playing() = shoot("playing") { it }

    @Test
    fun paused() = shoot("paused") { it.copy(playing = false, positionMs = 152_000) }

    @Test
    fun live() = shoot("live") { Track("Night Radio: beats to relax and study to", listOf("Night Radio"), null, playing = true, positionMs = 5_423_000) }
}
