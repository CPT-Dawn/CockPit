package dev.cptdawn.cockpit

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import dev.cptdawn.cockpit.panel.FullView
import java.io.File
import java.time.ZoneOffset
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The playback bar as drawn: paused, it dims, whatever it shows. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-mdpi")
class PlaybackBarTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val contract = File(System.getProperty("cockpit.contract") ?: "../../contract")

    /** The light the media panel's bar row gives off above the panel's own glass. */
    private fun barLight(track: Track): Pair<Double, Double> {
        val base = Screen.LinkLost.after(LinkEvent.Line(File(contract, "examples/v1/full.json").readText())) as Screen.Readings
        val telemetry = Telemetry()
        val shown = mutableStateOf(base)
        var at = 0L
        fun show(track: Track?): Double {
            val readings = base.copy(generatedAt = base.generatedAt.plusMillis(at / 1_000_000), time = base.time.plusMillis(at / 1_000_000), track = track)
            telemetry.heard(readings, nanos = at)
            shown.value = readings
            compose.mainClock.advanceTimeBy(1_500)
            compose.waitForIdle()
            at += 1_500_000_000L
            return light()
        }
        compose.mainClock.autoAdvance = false
        compose.setContent { FullView(shown.value, telemetry, zone = ZoneOffset.UTC) }
        val playing = show(track)
        val paused = show(track.copy(playing = false))
        val none = show(null)
        compose.mainClock.advanceTimeBy(1_500)
        return (playing - none) to (paused - none)
    }

    /** The summed luminance of the media panel's bottom row, where the bar lies. */
    private fun light(): Double {
        val view = compose.activity.window.decorView
        val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(picture))
        var sum = 0.0
        // The bar's row along the foot of the sound deck's slot.
        val deck = dev.cptdawn.cockpit.panel.Grid.deck
        for (y in (deck.bottom - 28).toInt() until (deck.bottom - 6).toInt()) for (x in (deck.x + 14).toInt() until (deck.right - 12).toInt()) {
            val p = picture.getPixel(x, y)
            sum += 0.2126 * Color.red(p) + 0.7152 * Color.green(p) + 0.0722 * Color.blue(p)
        }
        return sum
    }

    @Test
    fun aPausedRecordingDims() {
        val (playing, paused) = barLight(Track("Song A", listOf("Artist One"), "Album A", playing = true, positionMs = 61_250, lengthMs = 215_000))
        assertTrue("playing $playing, paused $paused", playing > 0 && paused < 0.75 * playing)
    }

    @Test
    fun aPausedLiveStreamDims() {
        val (playing, paused) = barLight(Track("Night Radio", listOf("Night Radio"), null, playing = true, positionMs = 5_423_000))
        assertTrue("playing $playing, paused $paused", playing > 0 && paused < 0.75 * playing)
    }
}
