package dev.cptdawn.cockpit.panel

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.cptdawn.cockpit.Command
import dev.cptdawn.cockpit.ControlState
import dev.cptdawn.cockpit.FAN_CONTROL
import dev.cptdawn.cockpit.FanMode
import dev.cptdawn.cockpit.Fans
import dev.cptdawn.cockpit.LocalControls
import dev.cptdawn.cockpit.described
import dev.cptdawn.cockpit.stage.Pane
import dev.cptdawn.cockpit.stage.Quiet
import dev.cptdawn.cockpit.stage.Rotor
import dev.cptdawn.cockpit.stage.staged
import java.util.Locale

/** The fan bay's height: the whole bay is the touch target, a fingertip tall. */
val FAN_BAY: Dp = 44.dp

/** The rotor's size in its bay. */
private val ROTOR: Dp = 40.dp

/** The drawn rotor turns once for this many of the real fan's turns, so 5000 RPM reads as a spin and not a blur. */
private const val SPIN_GEARING = 30f

/** How fast the drawn rotor turns, in degrees a second, for a fan at [rpm]: still for a fan the Host could not read. */
internal fun rotorDegreesPerSecond(rpm: Int?): Float = (rpm ?: 0) * 6f / SPIN_GEARING

private const val BLADES = 5

/**
 * A fan's bay at the foot of the CPU or GPU panel: its rotor spinning at the fan's speed, its RPM,
 * and the Fan mode's pill. One tap asks the Host for the other mode, for both fans (ADR 0002); the
 * bay shows pending until a Snapshot shows the change, and flashes back on a failed answer or none.
 * Max shows as an amber ring, a faster spin and airflow streaks. [name] tags it for tests.
 */
@Composable
fun FanBay(name: String, rpm: Int?, fans: Fans, accent: Color) {
    val controls = LocalControls.current
    val state = controls?.state(FAN_CONTROL) ?: ControlState.Idle
    val mode = fans.mode
    val shown = state.described { mode?.name?.lowercase(Locale.ROOT) ?: "custom" }
    val touch = if (controls != null) {
        Modifier.clickable(remember { MutableInteractionSource() }, indication = null) {
            val wanted = if (mode == FanMode.MAX) FanMode.AUTO else FanMode.MAX
            controls.touch(FAN_CONTROL, Command.fanMode(wanted)) { it.fans?.mode == wanted }
        }
    } else {
        Modifier
    }
    Row(
        Modifier.fillMaxWidth().height(FAN_BAY).testTag("fan-bay:$name").semantics { stateDescription = shown }.then(touch).staged(Quiet),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(Modifier.size(ROTOR).staged(remember(name, rpm, mode, accent) { Rotor(name, rotorDegreesPerSecond(rpm), max = mode == FanMode.MAX, accent) }))
        Spacer(Modifier.width(10.dp))
        Column {
            Txt("FAN", Type.label.copy(color = Palette.muted))
            Txt(rpm?.let { "$it RPM" } ?: "-- RPM", Type.value)
        }
        Spacer(Modifier.weight(1f))
        ModePill(mode, state)
    }
}

/** AUTO or MAX (CUSTOM for a speed set elsewhere): muted and breathing while pending, red while it flashes. */
@Composable
private fun ModePill(mode: FanMode?, state: ControlState) {
    val max = mode == FanMode.MAX
    val color = state.tint(Palette.muted) { if (max) Palette.amber else Palette.mint }
    val pane = remember(color, max, state is ControlState.Pending) {
        if (state is ControlState.Pending) {
            Pane(radius = 20f, fill = color.copy(alpha = 0.08f), edge = Palette.dim.copy(alpha = 0.75f), breath = 1.2f)
        } else {
            Pane(radius = 20f, fill = color.copy(alpha = if (max) 0.20f else 0.10f), edge = color.copy(alpha = 0.75f), halo = if (max) 12f else 0f)
        }
    }
    Box(Modifier.staged(pane).padding(horizontal = 10.dp, vertical = 3.dp)) {
        Txt(
            when (mode) {
                FanMode.MAX -> "MAX"
                FanMode.AUTO -> "AUTO"
                null -> "CUSTOM"
            },
            Type.label.copy(color = color),
        )
    }
}

/** Standby's small fan icon while the fans are on Max: a still rotor in amber. */
@Composable
fun MaxFanIcon(modifier: Modifier = Modifier) {
    Box(
        modifier.drawWithCache {
            onDrawBehind {
                val r = size.minDimension / 2
                drawCircle(Palette.amber.copy(alpha = 0.8f), r - 0.75.dp.toPx(), style = Stroke(1.5.dp.toPx()))
                for (i in 0 until BLADES) {
                    rotate(i * 360f / BLADES) {
                        drawLine(Palette.amber, center, Offset(center.x + r * 0.2f, center.y - r * 0.62f), 2.dp.toPx(), StrokeCap.Round)
                    }
                }
            }
        },
    )
}
