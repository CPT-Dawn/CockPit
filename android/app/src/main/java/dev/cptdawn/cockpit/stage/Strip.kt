package dev.cptdawn.cockpit.stage

import androidx.compose.ui.graphics.Color
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Lays ribbons of light into the frame's one strip, a pair of corners at a time: [lift] ends one
 * ribbon, and the next [rung] starts another.
 */
internal class Strip(private val frame: Frame) {
    private var open = false
    private var stripX = 0f
    private var stripY = 0f

    /** Ends the ribbon: the next rung starts a new one. */
    fun lift() {
        open = false
    }

    /** Two corners of the strip; a new strip starts from its first corner twice, so nothing joins it to the last. */
    fun rung(x1: Float, y1: Float, a1: Float, x2: Float, y2: Float, a2: Float, color: Color, edge: Float, sharp: Float) {
        val strips = frame.strips
        if (!open) {
            if (strips.count > 0) {
                strips.vertex(stripX, stripY, color, 0f, 0f, 0f)
                strips.vertex(x1, y1, color, 0f, 0f, 0f)
            }
            open = true
        }
        strips.vertex(x1, y1, color, a1, -edge, sharp)
        strips.vertex(x2, y2, color, a2, edge, sharp)
        stripX = x2
        stripY = y2
    }

    /** An arc of light, [share] of a circle from [start] turns past twelve o'clock, its strength going from [from] to [to]. */
    fun arc(x: Float, y: Float, r: Float, start: Float, share: Float, width: Float, color: Color, from: Float, to: Float) {
        if (share < .002f) return
        val steps = max(2, (share * 120).toInt())
        val half = width / 2 + .7f
        lift()
        for (i in 0..steps) {
            val angle = (start + share * i / steps) * TAU - TAU / 4
            val dx = cos(angle)
            val dy = sin(angle)
            val alpha = from + (to - from) * i / steps
            rung(x + dx * (r + half), y + dy * (r + half), alpha, x + dx * (r - half), y + dy * (r - half), alpha, color, 1f, half / 1.1f)
        }
    }

    private fun Batch.vertex(x: Float, y: Float, color: Color, alpha: Float, edge: Float, sharp: Float) = add { d, i ->
        d[i] = x
        d[i + 1] = y
        d[i + 2] = color.red * alpha
        d[i + 3] = color.green * alpha
        d[i + 4] = color.blue * alpha
        d[i + 5] = alpha
        d[i + 6] = edge
        d[i + 7] = sharp
    }
}
