package dev.cptdawn.cockpit.panel

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.cptdawn.cockpit.Command
import dev.cptdawn.cockpit.ControlState
import dev.cptdawn.cockpit.described
import dev.cptdawn.cockpit.LocalControls
import dev.cptdawn.cockpit.MIC_MUTE_CONTROL
import dev.cptdawn.cockpit.Mic

/** A deck switch's width, as layout E gives the mic and camera switches: about 62 across. */
internal val SWITCH_WIDTH = 62.dp

/**
 * The mic switch at the deck's end: one tap mutes every capture source, or unmutes them all (ADR
 * 0002). ON in mint; OFF dashed and muted; LIVE in red, breathing, whenever an app records from
 * an unmuted mic, whoever unmuted it. Muted while an app still records, it has its own look: OFF
 * and crossed, in the same red breathing glow, so a tap reads as "already muted". It stands on an
 * opaque plate, so its LIVE reads over any glow behind the deck. Muted and breathing while
 * pending, red while it flashes.
 */
@Composable
fun MicSwitch(mic: Mic, modifier: Modifier = Modifier) {
    val controls = LocalControls.current
    val state = controls?.state(MIC_MUTE_CONTROL) ?: ControlState.Idle
    val motion = LocalMotion.current
    val reading = when {
        mic.muted -> "OFF"
        mic.recording -> "LIVE"
        else -> "ON"
    }
    val look = if (mic.muted && mic.recording) "off, live" else reading.lowercase()
    val described = state.described { look }
    // Only the pass on top takes touch, so one tap sends one Command.
    val touch = if (controls != null && LocalPass.current != Pass.STILL) {
        Modifier.clickable(remember { MutableInteractionSource() }, indication = null) {
            val wanted = !mic.muted
            controls.touch(MIC_MUTE_CONTROL, Command.micMute(wanted)) { it.sound?.mic?.muted == wanted }
        }
    } else {
        Modifier
    }
    val live = mic.recording
    val color = state.tint(Palette.muted) {
        when {
            live -> Palette.crit
            mic.muted -> Palette.muted
            else -> Palette.mint
        }
    }
    val pending = state is ControlState.Pending
    val dashed = state == ControlState.Idle && mic.muted && !live
    Column(
        modifier
            .width(SWITCH_WIDTH)
            .fillMaxHeight()
            .testTag("mic")
            .semantics { stateDescription = described }
            .then(touch)
            .still {
                onDrawBehind {
                    val radius = CornerRadius(10.dp.toPx())
                    // The opaque plate: no glow behind the deck shows through the switch.
                    drawRoundRect(Palette.deep, cornerRadius = radius)
                    drawRoundRect(color.copy(alpha = if (dashed) 0.04f else 0.1f), cornerRadius = radius)
                    if (!pending && !live) {
                        val edge = 1.dp.toPx()
                        drawRoundRect(
                            color.copy(alpha = 0.7f),
                            topLeft = Offset(edge / 2, edge / 2),
                            size = Size(size.width - edge, size.height - edge),
                            cornerRadius = radius,
                            style = Stroke(edge, pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())) else null),
                        )
                    }
                }
            }
            .live {
                onDrawBehind {
                    val radius = CornerRadius(10.dp.toPx())
                    when {
                        pending -> drawRoundRect(Palette.dim.copy(alpha = 0.25f + 0.5f * motion.breathe(1.2)), cornerRadius = radius, style = Stroke(1.dp.toPx()))
                        // LIVE breathes slowly, never strobes: a red edge that swells and fades.
                        live -> {
                            val breath = motion.breathe(2.4)
                            drawRoundRect(color.copy(alpha = 0.12f + 0.16f * breath), cornerRadius = radius)
                            drawRoundRect(color.copy(alpha = 0.55f + 0.4f * breath), cornerRadius = radius, style = Stroke(1.5.dp.toPx()))
                        }
                    }
                }
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier.size(28.dp).then(auditedMark("mic:" + look.replace(", ", ":"))).still {
                onDrawBehind { drawMic(color, crossed = mic.muted) }
            },
        )
        Spacer(Modifier.height(6.dp))
        Txt(reading, Type.label.copy(color = color))
    }
}

/** The small mic Standby shows while the mic is live: red, still. */
@Composable
fun LiveMicIcon(modifier: Modifier = Modifier) {
    Box(modifier.still { onDrawBehind { drawMic(Palette.crit, crossed = false) } })
}

/** A microphone: its capsule, the cradle under it and its stand; struck through when [crossed]. */
private fun DrawScope.drawMic(color: Color, crossed: Boolean) {
    val u = size.minDimension / 24f
    val cx = size.width / 2
    val top = size.height / 2 - 10 * u
    drawRoundRect(color, Offset(cx - 3.5f * u, top), Size(7 * u, 12 * u), CornerRadius(3.5f * u))
    val stroke = Stroke(1.6f * u, cap = StrokeCap.Round)
    drawArc(color, 0f, 180f, false, Offset(cx - 6.5f * u, top + 2 * u), Size(13 * u, 13 * u), style = stroke)
    drawLine(color, Offset(cx, top + 15 * u), Offset(cx, top + 19 * u), 1.6f * u, StrokeCap.Round)
    drawLine(color, Offset(cx - 4 * u, top + 19.5f * u), Offset(cx + 4 * u, top + 19.5f * u), 1.6f * u, StrokeCap.Round)
    if (crossed) drawLine(color, Offset(cx - 8 * u, top), Offset(cx + 8 * u, top + 18 * u), 1.6f * u, StrokeCap.Round)
}
