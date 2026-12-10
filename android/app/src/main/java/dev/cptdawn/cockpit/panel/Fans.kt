package dev.cptdawn.cockpit.panel

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.unit.dp
import dev.cptdawn.cockpit.Command
import dev.cptdawn.cockpit.ControlState
import dev.cptdawn.cockpit.described
import dev.cptdawn.cockpit.FAN_CONTROL
import dev.cptdawn.cockpit.FanMode
import dev.cptdawn.cockpit.Fans
import dev.cptdawn.cockpit.LocalControls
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
    // Only the pass on top takes touch, so one tap sends one Command.
    val touch = if (controls != null && LocalPass.current != Pass.STILL) {
        Modifier.clickable(remember { MutableInteractionSource() }, indication = null) {
            val wanted = if (mode == FanMode.MAX) FanMode.AUTO else FanMode.MAX
            controls.touch(FAN_CONTROL, Command.fanMode(wanted)) { it.fans?.mode == wanted }
        }
    } else {
        Modifier
    }
    Row(
        Modifier.fillMaxWidth().height(FAN_BAY).testTag("fan-bay:$name").semantics { stateDescription = shown }.then(touch),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Rotor(rpm, max = mode == FanMode.MAX, accent, Modifier.size(ROTOR))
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
    val motion = LocalMotion.current
    val max = mode == FanMode.MAX
    val color = state.tint(Palette.muted) { if (max) Palette.amber else Palette.mint }
    val pending = state is ControlState.Pending
    Box(
        Modifier
            .still {
                onDrawBehind {
                    val radius = CornerRadius(size.height / 2)
                    drawRoundRect(color.copy(alpha = if (max && !pending) 0.18f else 0.08f), cornerRadius = radius)
                    if (!pending) drawRoundRect(color.copy(alpha = 0.7f), cornerRadius = radius, style = Stroke(1.dp.toPx()))
                }
            }
            .live {
                onDrawBehind {
                    if (pending) drawRoundRect(Palette.dim.copy(alpha = 0.25f + 0.5f * motion.breathe(1.2)), cornerRadius = CornerRadius(size.height / 2), style = Stroke(1.dp.toPx()))
                }
            }
            .padding(horizontal = 10.dp, vertical = 3.dp),
    ) {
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

/** The rotor, turning at the fan's speed geared down; ringed in amber with airflow streaks on Max. */
@Composable
private fun Rotor(rpm: Int?, max: Boolean, accent: Color, modifier: Modifier) {
    val ring = if (max) Palette.amber else Palette.faint
    Box(
        modifier.still {
            onDrawBehind {
                val stroke = (if (max) 2.dp else 1.dp).toPx()
                drawCircle(ring, size.minDimension / 2 - stroke / 2, style = Stroke(stroke))
            }
        },
    ) {
        val speed = rotorDegreesPerSecond(rpm)
        val blades = remember(accent) { blades(accent) }
        if (LocalPass.current == Pass.LIVE && LocalView.current.isHardwareAccelerated) {
            // On the tablet the turning parts go on a surface of their own (see [RotorSurface]).
            val density = LocalDensity.current
            val shade = LocalScrim.current
            val turnings = buildList {
                add(Turning("blades", speed, ROTOR - 10.dp, blades))
                if (max) add(Turning("airflow", speed / 3, ROTOR, airflow))
            }
            AndroidView(::RotorSurface, Modifier.requiredSize(ROTOR + 8.dp)) {
                it.density = density
                it.shade = shade
                it.turnings = turnings
            }
        } else {
            Spinning(degreesPerSecond = speed, Modifier.fillMaxSize().padding(5.dp), blades)
            // Airflow: three short arcs sweeping round the ring, slower than the blades.
            if (max) Spinning(degreesPerSecond = speed / 3, Modifier.fillMaxSize(), airflow)
        }
    }
}

/** The rotor's blades in [accent]: swept teardrops from the hub to the rim, round the hub. */
private fun blades(accent: Color): DrawScope.() -> Unit {
    // The blade's outline, kept for the size it was made for: the rotor draws it every frame.
    val path = Path()
    var madeFor = Size.Zero
    return {
        if (size != madeFor) {
            madeFor = size
            val c = Offset(size.width / 2, size.height / 2)
            val r = size.minDimension / 2
            path.reset()
            path.moveTo(c.x, c.y)
            path.quadraticTo(c.x + r * 0.55f, c.y - r * 0.55f, c.x + r * 0.15f, c.y - r)
            path.quadraticTo(c.x - r * 0.25f, c.y - r * 0.55f, c.x, c.y)
            path.close()
        }
        drawBlades(path, accent)
    }
}

private fun DrawScope.drawBlades(path: Path, accent: Color) {
    for (i in 0 until BLADES) rotate(i * 360f / BLADES) { drawPath(path, accent.copy(alpha = 0.75f)) }
    drawCircle(Palette.deep, size.minDimension * 0.14f)
    drawCircle(accent, size.minDimension * 0.08f)
}

/** Max's airflow: three short amber arcs just outside the ring. */
private val airflow: DrawScope.() -> Unit = {
    for (i in 0 until 3) {
        drawArc(
            Palette.amber.copy(alpha = 0.55f),
            startAngle = i * 120f,
            sweepAngle = 38f,
            useCenter = false,
            topLeft = Offset(-3.dp.toPx(), -3.dp.toPx()),
            size = Size(size.width + 6.dp.toPx(), size.height + 6.dp.toPx()),
            style = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round),
        )
    }
}

/**
 * A live layer turning [paint] at [degreesPerSecond], which may change from Snapshot to Snapshot
 * without a jump: the angle runs on from where it was. Nothing in the still pass.
 */
@Composable
private fun Spinning(degreesPerSecond: Float, modifier: Modifier, paint: DrawScope.() -> Unit) {
    if (LocalPass.current == Pass.STILL) return
    val angle = remember { mutableFloatStateOf(0f) }
    val speed by rememberUpdatedState(degreesPerSecond)
    LaunchedEffect(Unit) {
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                if (last != 0L) angle.floatValue = (angle.floatValue + speed * ((now - last) / 1e9f).coerceAtMost(0.1f)) % 360f
                last = now
            }
        }
    }
    Spacer(modifier.graphicsLayer { rotationZ = angle.floatValue }.drawBehind(paint))
}

/** Standby's small fan icon while the fans are on Max: a still rotor in amber. */
@Composable
fun MaxFanIcon(modifier: Modifier = Modifier) {
    Box(
        modifier.still {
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
