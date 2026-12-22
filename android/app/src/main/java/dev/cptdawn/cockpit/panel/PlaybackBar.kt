package dev.cptdawn.cockpit.panel

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.cptdawn.cockpit.Playback
import dev.cptdawn.cockpit.Track
import dev.cptdawn.cockpit.playTime
import dev.cptdawn.cockpit.stage.Figure
import dev.cptdawn.cockpit.stage.Pane
import dev.cptdawn.cockpit.stage.Progress
import dev.cptdawn.cockpit.stage.staged
import dev.cptdawn.cockpit.timeLeft
import dev.cptdawn.cockpit.timeSlot

/**
 * The playing track's bar beneath its title: the elapsed time, a fill that glides on between
 * Snapshots under a soft glowing playhead, and the time left. Paused, it dims and breathes; a live
 * stream shows a LIVE badge and a slow gleam in place of a length it does not have; with nothing
 * playing there is none. The stage writes the times as they run; [playback] holds no Compose state, so
 * it is the Snapshot's [track] that brings this up to date.
 */
@Composable
fun PlaybackBar(playback: Playback, track: Track?, modifier: Modifier = Modifier) {
    val telemetry = LocalTelemetry.current
    if (track == null || !playback.shown) return
    val length = playback.lengthMs
    val playing = playback.playing
    val position = playback.positionMs(telemetry.heardNanos)
    val elapsed = playTime(position)
    // Room for the longest either time takes, a recording's length, so the bar keeps its width as
    // they count; a live stream's elapsed time widens it only as it gains a digit.
    val template = timeSlot(length?.let { playTime(it.toDouble()) } ?: elapsed)
    val color = if (playing) Palette.dim else Palette.muted
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Time(elapsed, template, color, end = true, playing, length) { playTime(playback.positionMs(System.nanoTime())) }
        Spacer(Modifier.width(10.dp))
        Spacer(Modifier.weight(1f).fillMaxHeight().staged(remember(playback) { Progress(playback) }))
        Spacer(Modifier.width(10.dp))
        if (length == null) {
            LiveBadge()
        } else {
            Time(timeLeft(position, length), "\u2212" + template, color, end = false, playing, length) { timeLeft(playback.positionMs(System.nanoTime()), length) }
        }
    }
}

/** A time that runs: [now] while it plays, [shown] (which a test's audit reads) in the room [template] needs. [now] counts from the track's [length], so another length is another time. */
@Composable
private fun Time(shown: String, template: String, color: Color, end: Boolean, playing: Boolean, length: Long?, now: () -> String) {
    val glyphs = rememberGlyphs(Type.small)
    val density = LocalDensity.current
    val figure = remember(shown, template, color, playing, length, density) {
        Figure(now, Type.small.face(), glyphs.baseline / density.density, color, if (end) TextAlign.End else TextAlign.Start, moving = { playing })
    }
    Spacer(with(density) { Modifier.size(glyphs.width(template).toDp(), glyphs.height.toDp()) }.then(auditedText(shown, overflows = glyphs.width(shown) > glyphs.width(template) + 1)).staged(figure))
}

/** A live stream's badge: a calm pulsing dot and the word. */
@Composable
private fun LiveBadge() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Spacer(Modifier.size(6.dp).staged(remember { Pane(radius = 3f, edge = Palette.cyan, stroke = 6f, breath = 2.8f, halo = 8f) }))
        Spacer(Modifier.width(6.dp))
        LiveText("LIVE", Type.label.copy(color = Palette.cyan), "LIVE")
    }
}
