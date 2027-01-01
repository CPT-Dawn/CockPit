package dev.cptdawn.cockpit

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.junit4.v2.createComposeRule
import dev.cptdawn.cockpit.panel.FullView
import dev.cptdawn.cockpit.panel.Grid
import dev.cptdawn.cockpit.stage.Figure
import dev.cptdawn.cockpit.stage.LocalStage
import dev.cptdawn.cockpit.stage.Progress
import dev.cptdawn.cockpit.stage.Stage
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

/** The playback bar the sound deck hands to the stage: there while a track has a position, and only then. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-mdpi")
class PlaybackBarTest {
    @get:Rule
    val compose = createComposeRule()

    private val contract = File(System.getProperty("cockpit.contract") ?: "../../contract")
    private val base = Screen.LinkLost.after(LinkEvent.Line(File(contract, "examples/v1/full.json").readText())) as Screen.Readings
    private val stage = Stage()
    private val telemetry = Telemetry()
    private val shown = mutableStateOf(base.copy(track = null))

    private var second = 0L

    /** A Snapshot a second later, with this [track]. */
    private fun show(track: Track?) {
        val at = base.generatedAt.plusSeconds(++second)
        val readings = base.copy(track = track, generatedAt = at, time = at)
        telemetry.heard(readings, nanos = second * 1_000_000_000L)
        shown.value = readings
        compose.waitForIdle()
    }

    private fun bars() = stage.nodes().filter { it.node is Progress }

    /** The figures on the row of the bar at [bar]. */
    private fun figuresBeside(bar: Rect) = stage.nodes().filter { it.node is Figure && it.at.center.y in bar.top..bar.bottom }

    private fun start() = compose.setContent { CompositionLocalProvider(LocalStage provides stage) { FullView(shown.value, telemetry, zone = ZoneOffset.UTC) } }

    private val song = Track("Song A", listOf("Artist One"), "Album A", playing = true, positionMs = 61_250, lengthMs = 215_000)

    @Test
    fun theBarLiesAlongTheFootOfTheDeckWhileATrackHasAPosition() {
        start()
        assertEquals("nothing plays", 0, bars().size)
        show(song)
        val at = bars().single().at
        assertTrue("$at", at.left >= Grid.deck.x && at.right <= Grid.deck.right && at.top > Grid.deck.y + 80 && at.bottom <= Grid.deck.bottom)
        show(null)
        assertEquals("it goes with the track", 0, bars().size)
    }

    @Test
    fun theBarComesUpWhenATracksPositionFollowsItsTitle() {
        start()
        show(song.copy(positionMs = null))
        assertEquals(0, bars().size)
        show(song)
        assertEquals(1, bars().size)
    }

    @Test
    fun theTimeLeftFollowsTheNextTracksOwnLength() {
        start()
        // One ends, and the bar runs back from there for the next: both read no time left as the track changes.
        show(song.copy(playing = false, positionMs = 180_000, lengthMs = 180_000))
        show(Track("Song B", listOf("Artist Two"), "Album B", playing = false, positionMs = 0, lengthMs = 240_000))
        val at = bars().single().at
        val left = figuresBeside(at).first { it.at.left > at.right }.node as Figure
        assertEquals("\u22124:00", left.text().toString())
    }

    @Test
    fun aPausedTracksTimesHoldStill() {
        start()
        show(song)
        val at = bars().single().at
        fun times() = figuresBeside(at).filter { it.at.left < Grid.deck.x + 500 }.map { it.node as Figure }
        assertEquals(2, times().size)
        assertTrue("playing, they run", times().all { it.moving() })
        show(song.copy(playing = false))
        assertTrue("paused, they hold", times().none { it.moving() })
    }
}
