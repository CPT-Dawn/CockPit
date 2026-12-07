package dev.cptdawn.cockpit.panel

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.DrawResult
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import dev.cptdawn.cockpit.Playback
import dev.cptdawn.cockpit.playTime
import dev.cptdawn.cockpit.timeLeft
import dev.cptdawn.cockpit.timeSlot
import kotlin.math.max

/**
 * The playing track's bar beneath its title: the elapsed time, a fill that glides on between
 * Snapshots with a soft glowing playhead, and the time left. Paused, it dims and breathes; a live
 * stream shows a LIVE badge and a slow shimmer in place of a length it does not have; with nothing
 * playing it folds away. Every motion is slow and soft, so nothing strobes.
 */
@Composable
fun PlaybackBar(playback: Playback, modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    // Read so each Snapshot recomposes the bar: it may have come, gone or changed its length.
    motion.beat()
    if (!playback.shown && playback.unfold.value == 0f && !playback.unfold.moving) return
    val length = playback.lengthMs
    val position by remember(playback, motion) { derivedStateOf { playback.positionMs(motion.frame()) } }
    val elapsed by remember(playback, motion) { derivedStateOf { playTime(position) } }
    val left by remember(playback, motion, length) { derivedStateOf { length?.let { timeLeft(position, it) } } }
    // Room for the longest either time takes, a recording's length, so the bar keeps its width as
    // they count; a live stream's elapsed time widens it only as it gains a digit.
    val template = timeSlot(length?.let { playTime(it.toDouble()) } ?: elapsed)
    Row(
        modifier.graphicsLayer {
            // Folding away: it fades and flattens onto its line. Paused, all of it dims and
            // breathes slowly, whatever it shows.
            motion.beat()
            if (playback.unfold.moving || !playback.playing) motion.frame()
            val u = playback.unfold.value.coerceIn(0f, 1f)
            val glow = if (playback.playing) 1f else 0.42f + 0.16f * motion.breathe(5.0)
            alpha = u * glow
            scaleY = 0.2f + 0.8f * u
            transformOrigin = TransformOrigin(0.5f, 0.5f)
        },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LiveText(elapsed, Type.small.copy(color = Palette.dim), template, end = true)
        Spacer(Modifier.width(10.dp))
        Spacer(Modifier.weight(1f).fillMaxHeight().live { drawBar(playback, motion) })
        Spacer(Modifier.width(10.dp))
        val remaining = left
        if (remaining == null) {
            LiveBadge()
        } else {
            LiveText(remaining, Type.small, "\u2212" + template)
        }
    }
}

/** The bar itself: its groove, its fill and playhead, or a live stream's shimmer. */
private fun CacheDrawScope.drawBar(playback: Playback, motion: Motion): DrawResult {
        val groove = 4.dp.toPx()
        val band = 72.dp.toPx()
        val head = 3.dp.toPx()
        val glow = 8.dp.toPx()
        return onDrawBehind {
            val now = motion.frame()
            val y = (size.height - groove) / 2
            val radius = CornerRadius(groove / 2, groove / 2)
            val w = size.width
            drawRoundRect(Palette.outline.copy(alpha = 0.10f), topLeft = Offset(0f, y), size = Size(w, groove), cornerRadius = radius)
            val fraction = playback.fraction(now)
            if (fraction == null) {
                // A live stream: the whole groove lit softly, a gleam drifting along it every 7 s
                // while it plays.
                drawRoundRect(Palette.cyan.copy(alpha = 0.22f), topLeft = Offset(0f, y), size = Size(w, groove), cornerRadius = radius)
                if (!playback.playing) return@onDrawBehind
                val x = -band + motion.cycle(7.0) * (w + band)
                val gleam = Brush.horizontalGradient(listOf(Color.Transparent, Palette.cyan.copy(alpha = 0.55f), Color.Transparent), startX = x, endX = x + band)
                clipRect(0f, y, w, y + groove) { drawRect(gleam, topLeft = Offset(x, y), size = Size(band, groove)) }
                return@onDrawBehind
            }
            // Paused, the bar's row dims as a whole; its fill turns from mint to grey.
            val tone = if (playback.playing) Palette.mint else Palette.dim
            val x = w * fraction
            if (x >= 0.5f) {
                drawRoundRect(
                    Brush.horizontalGradient(listOf(tone.copy(alpha = 0.35f), tone.copy(alpha = 0.95f)), startX = 0f, endX = max(x, 1f)),
                    topLeft = Offset(0f, y),
                    size = Size(max(x, groove), groove),
                    cornerRadius = radius,
                )
            }
            // The playhead: a soft glow, breathing gently, round a small bright core.
            val c = Offset(x.coerceIn(head, w - head), size.height / 2)
            drawCircle(tone.copy(alpha = 0.14f + 0.08f * motion.breathe(3.0)), glow, c)
            drawCircle(tone.copy(alpha = 0.22f), glow * 0.55f, c)
            drawCircle(Palette.text.copy(alpha = 0.92f), head, c)
        }
}

/** A live stream's badge: a calm pulsing dot and the word. */
@Composable
private fun LiveBadge() {
    val motion = LocalMotion.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Spacer(
            Modifier.size(6.dp).live {
                onDrawBehind { drawCircle(Palette.cyan.copy(alpha = 0.45f + 0.45f * motion.breathe(2.8)), size.minDimension / 2) }
            },
        )
        Spacer(Modifier.width(6.dp))
        LiveText("LIVE", Type.label.copy(color = Palette.cyan), "LIVE")
    }
}
