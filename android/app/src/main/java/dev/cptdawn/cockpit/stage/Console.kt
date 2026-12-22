package dev.cptdawn.cockpit.stage

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Draws the lit marks of the views' panels: panes, bars, a slider's thumb, the beacon and the album's glow. */
internal class Console(private val frame: Frame) {
    fun aurora(node: Aurora, at: Rect) {
        val behind = frame.behind
        for (spot in node.glow.spots()) {
            val cx = at.left + spot.x * at.width
            val cy = at.top + spot.y * at.height
            val color = Color(spot.color)
            val rx = spot.radius * at.width * .62f
            // Clipped to the pane by hand: a wide soft lens that ends inside it.
            behind.box(cx.coerceIn(at.left + 60f, at.right - 60f), at.center.y + (cy - at.center.y) * .25f, 30f, 4f, 4f, color, spot.alpha * .85f, soft = min(rx, at.height * .5f - 5f), add = 1f, glow = -1f)
        }
    }

    fun bar(node: Bar, at: Rect) {
        val front = frame.front
        val power = frame.power
        val h = at.height
        val r = h / 2
        if (node.groove) front.box(at.center.x, at.center.y, at.width / 2, r, r, SLATE, .11f)
        val level = (node.glide?.value ?: node.level).coerceIn(0f, 1f) * power
        val x0 = at.left + at.width * node.from * power
        val w = at.width * (level - node.from * power)
        if (w < .5f) return
        val long = max(w, h)
        front.box(x0 + long / 2, at.center.y, long / 2, r, r, node.color, .42f * node.alpha, node.color, node.alpha, glow = .55f)
        if (!node.head) return
        val speed = min(1f, abs(node.glide?.velocity ?: 0f) * 3f)
        val x = x0 + long - r
        front.dot(x, at.center.y, r * .62f, mix(node.color, INK, .75f), .95f * node.alpha, glow = .8f + speed)
        front.spark(x, at.center.y, 9f + 8f * speed, node.color, (.35f + .4f * speed) * node.alpha)
    }

    fun progress(node: Progress, at: Rect) {
        val front = frame.front
        val playback = node.playback
        val u = playback.unfold.value.coerceIn(0f, 1f)
        if (u <= 0f) return
        val dim = u * if (playback.playing) 1f else .42f + .16f * frame.breathe(5.0)
        val y = at.center.y
        front.box(at.center.x, y, at.width / 2, 1.6f, 1.6f, SLATE, .16f * u)
        val fraction = playback.fraction(frame.now)
        val spots = frame.telemetry.glow.spots()
        val tint = if (spots.isEmpty()) MINT else mix(Color(spots[0].color), INK, .35f)
        if (fraction == null) {
            // A live stream has no length: the groove is lit, and a gleam runs along it while it plays.
            front.box(at.center.x, y, at.width / 2, 1.6f, 1.6f, Color(0xFF5AD7FF), .28f * dim, glow = .4f)
            if (!playback.playing) return
            val x = at.left + 40f + ((frame.clock / 7.0) % 1.0).toFloat() * (at.width - 80f)
            front.box(x - 18f, y, 18f, 1.6f, 1.6f, Color(0xFF5AD7FF), 0f, Color(0xFF5AD7FF), .9f * dim, glow = .8f)
            front.box(x + 18f, y, 18f, 1.6f, 1.6f, Color(0xFF5AD7FF), .9f * dim, Color(0xFF5AD7FF), 0f, glow = .8f)
            return
        }
        val x = at.left + at.width * fraction
        val w = max(3.2f, x - at.left)
        front.box(at.left + w / 2, y, w / 2, 1.6f, 1.6f, tint, .35f * dim, tint, .95f * dim, glow = .5f)
        front.spark(x, y, 11f + 2f * frame.breathe(3.0), tint, .55f * dim)
        front.dot(x.coerceIn(at.left + 3f, at.right - 3f), y, 3f, INK, .95f * dim, glow = .8f)
    }

    fun pageBar(node: PageBar, at: Rect) {
        val front = frame.front
        front.box(at.center.x, at.center.y, at.width / 2, at.height / 2, at.height / 2, node.color, .18f)
        val millis = frame.hostMillis() ?: return
        val w = at.width * ((millis / 1000.0) % node.seconds / node.seconds).toFloat()
        if (w > .5f) front.box(at.left + w / 2, at.center.y, w / 2, at.height / 2, at.height / 2, node.color, .75f, glow = .4f)
    }

    fun pane(node: Pane, at: Rect) {
        val front = frame.front
        val age = node.since?.let { (frame.wall - it).toFloat() } ?: 99f
        val lift = .20f * (1f - (age / .8f).coerceIn(0f, 1f))
        val breath = if (node.breath > 0f) .60f + .40f * frame.breathe(node.breath.toDouble()) else 1f
        val x = at.center.x
        val y = at.center.y
        val hx = at.width / 2 + node.outset
        val hy = at.height / 2
        if (node.halo > 0f) front.box(x, y, hx, hy, node.radius, node.edge, .55f * breath * node.edge.alpha, stroke = node.stroke, soft = node.halo, add = 1f, glow = -.8f)
        val fill = node.fill.alpha + if (node.since != null) lift else 0f
        if (fill > 0f) front.box(x, y, hx, hy, node.radius, node.fill.copy(alpha = 1f), fill, glow = if (node.edge.alpha > 0f) 0f else node.glow)
        if (node.edge.alpha > 0f) front.box(x, y, hx, hy, node.radius, node.edge.copy(alpha = 1f), node.edge.alpha * breath, stroke = node.stroke, glow = node.glow)
        if (node.sweep && age < .6f) {
            val sx = at.left + at.width * (age / .6f)
            front.box(sx, at.top + .5f, min(30f, hx), 1f, 1f, INK, .5f, soft = 8f, add = 1f, glow = 1f)
        }
    }

    fun thumb(node: Thumb, at: Rect) {
        val front = frame.front
        val x = at.left + at.width * node.level.coerceIn(0f, 1f)
        val y = at.center.y
        val breath = if (node.breath > 0f) .35f + .5f * frame.breathe(node.breath.toDouble()) else 1f
        front.spark(x, y, 22f, node.color, .5f * breath)
        front.dot(x, y, 9f, Color(0xFF0A1220), 1f)
        front.box(x, y, 9f, 9f, 9f, node.color, breath, stroke = 2f, glow = .9f)
        front.dot(x, y, 3f, node.color, breath, glow = .8f)
    }

    fun beacon(node: Beacon, at: Rect) {
        val front = frame.front
        val x = at.center.x
        val y = at.center.y
        val r = at.width / 2
        for (k in 0..1) {
            val t = ((frame.clock / 3.6 + k * .5) % 1.0).toFloat()
            front.box(x, y, 3f + (r - 3f) * t, 3f + (r - 3f) * t, r, node.color, .5f * (1f - t), stroke = 1f, glow = .5f)
        }
        front.spark(x, y, 12f, node.color, .5f + .3f * frame.breathe(3.6))
        front.dot(x, y, 3.2f, node.color, .95f, glow = 1f)
    }
}
