package dev.cptdawn.cockpit

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import dev.cptdawn.cockpit.panel.FullView
import dev.cptdawn.cockpit.panel.LocalPass
import dev.cptdawn.cockpit.panel.LocalScrim
import dev.cptdawn.cockpit.panel.Pass
import dev.cptdawn.cockpit.panel.Palette
import dev.cptdawn.cockpit.panel.StandbyView

private val big = TextStyle(color = Palette.text, fontSize = 64.sp, textAlign = TextAlign.Center)
private val small = TextStyle(color = Palette.dim, fontSize = 28.sp, textAlign = TextAlign.Center)

/** How long a view takes to rise out of black when the CockPit changes view. */
private const val FADE_MILLIS = 700

/**
 * What the tablet shows: black without a link, the full view while the PC is in use, Standby
 * while it is idle or locked, a plea to update on a newer Snapshot version. A black [scrim] of
 * that opacity lies over the readings, on top of both passes (see View.scrim).
 */
@Composable
fun CockPit(screen: Screen, telemetry: Telemetry, scrim: Float = 0f, controls: Controls? = null) {
    // Over the still view, the live one adds only the full view's motion.
    val live = LocalPass.current == Pass.LIVE
    when (screen) {
        Screen.LinkLost -> if (!live) Box(Modifier.fillMaxSize().background(Color.Black))
        is Screen.UpdateApp -> if (!live) Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                BasicText("Update the app", style = big)
                BasicText("The Host sends Snapshot version ${screen.version}; this app reads version $SNAPSHOT_VERSION.", style = small)
            }
        }
        is Screen.Readings -> {
            val view = screen.view
            FadeIn(view) {
                if (view == View.STANDBY) {
                    // Standby takes no touch (ADR 0002): nobody at the desk may work a Control while the PC is idle or locked.
                    Untouchable { StandbyView(screen, telemetry) }
                } else {
                    CompositionLocalProvider(LocalControls provides controls, LocalScrim provides scrim) { FullView(screen, telemetry) }
                }
            }
            // The live pass lies over the still one, so its shade covers both, once.
            if (live && scrim > 0f) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = scrim)))
        }
    }
    // One pass runs the Controls' clocks.
    if (controls != null && LocalPass.current != Pass.STILL) ControlTimers(controls)
}

/** Swallows every touch before anything in [content] sees it. */
@Composable
private fun Untouchable(content: @Composable () -> Unit) {
    Box(
        Modifier.fillMaxSize().pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
            }
        },
    ) { content() }
}

/** Raises [content] out of black each time [view] changes, without an offscreen layer. */
@Composable
private fun FadeIn(view: View, content: @Composable () -> Unit) {
    key(view) {
        val shown = remember { Animatable(0f) }
        LaunchedEffect(Unit) { shown.animateTo(1f, tween(FADE_MILLIS, easing = LinearOutSlowInEasing)) }
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                alpha = shown.value
                compositingStrategy = CompositingStrategy.ModulateAlpha
            },
        ) { content() }
    }
}
