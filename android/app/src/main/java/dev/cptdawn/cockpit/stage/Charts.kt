package dev.cptdawn.cockpit.stage

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import dev.cptdawn.cockpit.HISTORY_WINDOW
import dev.cptdawn.cockpit.History
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Draws the charts: the last minutes of some readings as ribbons of light. */
internal class Charts(private val frame: Frame, private val strip: Strip) {
    /** A chart's points, rebuilt once a Snapshot. */
    private class Drawn(val traces: List<Trace>, val haze: Haze?) {
        /** The Telemetry's generation the points were built from. */
        var built = -1
    }

    /** The least and the most of a chart's band at each sample, thinned to a few pixels apart. */
    private class Haze(width: Float, seconds: Float) {
        val least = Trace(width, seconds, pitch = 4f)
        val most = Trace(width, seconds, pitch = 4f)

        fun update(histories: List<History>) {
            most.envelope(histories, largest = true)
            least.envelope(histories, largest = false)
        }
    }

    private val charts = HashMap<Placed, Drawn>()

    /** Forgets every chart but those of the nodes [here]. */
    fun keep(here: Set<Placed>) {
        charts.keys.retainAll(here)
    }

    fun chart(placed: Placed, node: Chart, at: Rect) {
        val telemetry = frame.telemetry
        val front = frame.front
        val power = frame.power
        val seconds = HISTORY_WINDOW.seconds.toFloat()
        if (node.grid) {
            for (k in 0..3) front.box(at.center.x, at.top + at.height * k / 4, at.width / 2, .5f, 0f, SLATE, .055f)
            front.box(at.center.x, at.bottom, at.width / 2, .5f, 0f, SLATE, .20f)
            for (m in 1..4) front.box(at.left + at.width * m / 5, at.center.y, .5f, at.height / 2, 0f, SLATE, .045f)
        }
        val drawn = charts.getOrPut(placed) {
            Drawn(node.series.map { Trace(at.width, seconds) }, node.band?.let { Haze(at.width, seconds) })
        }
        val millis = frame.hostMillis() ?: return
        if (drawn.built != telemetry.generation) {
            drawn.built = telemetry.generation
            for ((i, series) in node.series.withIndex()) drawn.traces[i].update(series.history)
            node.band?.let { drawn.haze?.update(it()) }
        }
        val floor = node.floor()
        val span = max(node.top() - floor, 1e-6f)
        fun y(value: Float) = at.bottom - at.height * ((value - floor) / span * power).coerceIn(0f, 1.03f)
        val haze = drawn.haze
        if (haze != null && haze.most.drawn) {
            val x0 = at.right - ((millis - haze.most.anchor) * haze.most.pxPerMs).toFloat()
            hazeOver(haze.most, haze.least, x0, at, node.bandColor, ::y)
        }
        for ((i, series) in node.series.withIndex()) {
            val trace = drawn.traces[i]
            if (!trace.drawn) continue
            val history = series.history
            val x0 = at.right - ((millis - trace.anchor) * trace.pxPerMs).toFloat()
            // The head walks from the trace's last sample to the newest over the gap, so nothing jumps.
            val walked = headMillis(trace.anchor, history.millisAt(history.size - 1), millis, telemetry.cadence)
            val headX = min(at.right, at.right - ((millis - walked) * trace.pxPerMs).toFloat())
            val headY = y(series.head.value)
            val headShows = !history.valueAt(history.size - 1).isNaN()
            if (node.fill) under(trace, x0, headX, headY, headShows, at, series.color, ::y)
            ribbon(trace, x0, headX, headY, headShows, at, series.color, node.width, ::y)
            if (node.dot && headShows) {
                val t = ((frame.clock / 2.8) % 1.0).toFloat()
                if (t < .5f) front.box(headX, headY, 3f + 11f * t, 3f + 11f * t, 20f, series.color, .5f * (1f - t * 2), stroke = 1f)
                front.spark(headX, headY, 10f, series.color, .8f)
                front.dot(headX, headY, 2.2f, INK, .95f, glow = 1f)
            }
        }
    }

    /** How much of a chart's light shows at [x]: it fades in from the left, so nothing pops as it scrolls off. */
    private fun fadeAt(x: Float, at: Rect): Float = ((x - at.left) / 22f).coerceIn(0f, 1f)

    /** The light under a series, fading toward the floor. */
    private inline fun under(trace: Trace, x0: Float, headX: Float, headY: Float, head: Boolean, at: Rect, color: Color, y: (Float) -> Float) {
        strip.lift()
        for (i in 0..trace.size) {
            val last = i == trace.size
            if (last && (!head || trace.size == 0 || trace.value[i - 1].isNaN())) break
            val v = if (last) 0f else trace.value[i]
            if (v.isNaN()) {
                strip.lift()
                continue
            }
            val x = if (last) headX else x0 + trace.x[i]
            if (x < at.left) continue
            val py = if (last) headY else y(v)
            strip.rung(x, py, .30f * fadeAt(x, at), x, at.bottom, 0f, color, 0f, 99f)
        }
    }

    /** The haze between the least and the most of a chart's band. */
    private inline fun hazeOver(most: Trace, least: Trace, x0: Float, at: Rect, color: Color, y: (Float) -> Float) {
        strip.lift()
        for (i in 0 until min(most.size, least.size)) {
            val x = x0 + most.x[i]
            if (x < at.left) continue
            if (most.value[i].isNaN()) {
                strip.lift()
                continue
            }
            val a = color.alpha * fadeAt(x, at)
            strip.rung(x, y(most.value[i]), a, x, y(least.value[i]), a * .25f, color, 0f, 99f)
        }
    }

    private val px = FloatArray(1_024)
    private val py = FloatArray(1_024)

    /** A series as a ribbon of light, its joints mitred. */
    private inline fun ribbon(trace: Trace, x0: Float, headX: Float, headY: Float, head: Boolean, at: Rect, color: Color, width: Float, y: (Float) -> Float) {
        var n = 0
        for (i in 0..trace.size) {
            val end = i == trace.size
            val gap = !end && trace.value[i].isNaN()
            if (end && head && n > 0) {
                px[n] = headX
                py[n++] = headY
            }
            if (!end && !gap) {
                val x = x0 + trace.x[i]
                if (x >= at.left && n < px.size - 1) {
                    px[n] = x
                    py[n++] = y(trace.value[i])
                }
            }
            if ((gap || end) && n > 0) {
                lay(n, at, color, width)
                n = 0
            }
        }
    }

    private fun lay(n: Int, at: Rect, color: Color, width: Float) {
        if (n < 2) return
        strip.lift()
        // Half a pixel past its width on either side, for the feather.
        val half = width / 2 + .7f
        for (i in 0 until n) {
            val a = max(0, i - 1)
            val b = min(n - 1, i + 1)
            var tx = px[b] - px[a]
            var ty = py[b] - py[a]
            val length = max(1e-3f, sqrt(tx * tx + ty * ty))
            tx /= length
            ty /= length
            // Across a sharp peak the averaged normal thins the line: widen it back, up to twice.
            val sx = px[b] - px[i]
            val sy = py[b] - py[i]
            val sl = max(1e-3f, sqrt(sx * sx + sy * sy))
            val miter = if (i == 0 || i == n - 1) 1f else min(2f, 1f / max(.5f, abs((sx * tx + sy * ty) / sl)))
            val nx = -ty * half * miter
            val ny = tx * half * miter
            val alpha = fadeAt(px[i], at)
            strip.rung(px[i] + nx, py[i] + ny, alpha, px[i] - nx, py[i] - ny, alpha, color, 1f, half / 1.1f)
        }
    }
}
