package dev.cptdawn.cockpit.panel

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.cptdawn.cockpit.Telemetry
import dev.cptdawn.cockpit.stage.LocalStage
import java.time.LocalTime
import kotlin.math.min

/** The design space: inside the frame 1 dp is one design pixel, scaled to fill the tablet. */
const val DESIGN_WIDTH = 1280f
const val DESIGN_HEIGHT = 800f

/** A panel's place in the design space, in dp. */
data class Area(val x: Float, val y: Float, val width: Float, val height: Float) {
    val right get() = x + width
    val bottom get() = y + height

    val rect get() = Rect(x, y, right, bottom)
}

/** The readings the instruments of this view follow. */
val LocalTelemetry = staticCompositionLocalOf<Telemetry> { error("no Telemetry: put the panel inside a view") }

/**
 * The 1280x800 design space scaled to fill the screen, the whole frame orbiting a pixel or two
 * every 90 s against burn-in. It draws nothing: the stage under the window draws the sky and the
 * glass of [panes], at [time] of day, and lights the edge while there is an [alarm].
 */
@Composable
fun DesignFrame(panes: List<Area>, hostSeconds: Long, time: LocalTime, alarm: Boolean = false, content: @Composable BoxScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val scale = min(constraints.maxWidth / DESIGN_WIDTH, constraints.maxHeight / DESIGN_HEIGHT)
        val (dx, dy) = ORBIT[orbitStep(hostSeconds).mod(ORBIT.size.toLong()).toInt()]
        val stage = LocalStage.current
        val hour = time.hour + time.minute / 60f
        if (stage != null) SideEffect { stage.set(panes.map { it.rect }, dx, dy, hour, alarm) }
        CompositionLocalProvider(LocalDensity provides Density(scale, 1f)) {
            val (screen, audited) = auditArea()
            Box(Modifier.requiredSize(DESIGN_WIDTH.dp, DESIGN_HEIGHT.dp).offset { IntOffset(dx, dy) }.then(audited)) {
                CompositionLocalProvider(LocalScreen provides screen) { content() }
            }
        }
    }
}

/** How long the frame rests at each step of its orbit. */
const val ORBIT_SECONDS = 90L

/** The orbit's step at [hostSecond]: it moves on once every [ORBIT_SECONDS]. */
fun orbitStep(hostSecond: Long): Long = Math.floorDiv(hostSecond, ORBIT_SECONDS)

/** Whole-pixel offsets the frame walks through, never more than 2 px from home. */
private val ORBIT = listOf(0 to 0, 1 to 0, 1 to 1, 0 to 1, -1 to 1, -1 to 0, -1 to -1, 0 to -1, 1 to -1, 2 to 0, 0 to 2, -2 to 0, 0 to -2)

/** Places a panel's content at its [area]. */
fun Modifier.at(area: Area): Modifier = absoluteOffset(area.x.dp, area.y.dp).size(area.width.dp, area.height.dp)
