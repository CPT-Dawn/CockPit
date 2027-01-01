package dev.cptdawn.cockpit

import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import dev.cptdawn.cockpit.panel.FullView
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

/** The sound deck's switches are drawn above the album glow, so their LIVE reads over it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-mdpi")
class LiveOverGlowTest {
    @get:Rule
    val compose = createComposeRule()

    private val contract = File(System.getProperty("cockpit.contract") ?: "../../contract")

    /**
     * Every tagged node under [node] in the order it is drawn: a node before its children, and
     * siblings as they stack, so of two nodes apart the later one is drawn over the earlier.
     */
    private fun drawOrder(node: SemanticsNode): List<String> =
        listOfNotNull(node.config.getOrNull(SemanticsProperties.TestTag)) + node.children.flatMap(::drawOrder)

    @Test
    fun theMicsLiveAndTheCameraSwitchAreDrawnAboveTheAlbumGlow() {
        val full = Screen.LinkLost.after(LinkEvent.Line(File(contract, "examples/v1/full.json").readText())) as Screen.Readings
        val live = full.copy(sound = full.sound!!.copy(mic = Mic(muted = false, recording = true)))
        assertTrue("the track has colours, so the glow is lit", live.track!!.colours.isNotEmpty())
        val telemetry = Telemetry().apply { heard(live, nanos = 0) }
        compose.mainClock.autoAdvance = false
        compose.setContent { FullView(live, telemetry, zone = ZoneOffset.UTC) }
        compose.mainClock.advanceTimeBy(1_500)
        compose.waitForIdle()

        assertEquals("live", compose.onNodeWithTag("mic").fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))
        val order = drawOrder(compose.onRoot(useUnmergedTree = true).fetchSemanticsNode())
        val glow = order.indexOf("albumglow")
        assertTrue("the glow is drawn: $order", glow >= 0)
        for (control in listOf("mic", "camera")) {
            assertTrue("$control is drawn after the glow, over it: $order", order.indexOf(control) > glow)
        }
    }
}
