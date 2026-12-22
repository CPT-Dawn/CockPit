package dev.cptdawn.cockpit.stage

import android.content.res.Resources
import dev.cptdawn.cockpit.R
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** The height of Standby's horizon at [x]. */
internal fun horizon(x: Float): Float = 1880f - sqrt(1480f * 1480f - (x - 640f) * (x - 640f))

/** Standby's sky: the real stars and moon over the PC, one constellation at a time, and the comet of the hour. */
internal class Night(private val frame: Frame, private val figures: Figures, private val resources: Resources) {
    /** Standby's stars, the real ones; which constellation is lit, and since when. */
    val firmament by lazy { resources.openRawResource(R.raw.firmament).bufferedReader().useLines { Firmament(it) } }
    private var figure: Firmament.Figure? = null
    private var figureAt = 0.0
    var moonX = 0f
        private set
    var moonY = -999f
        private set

    /** The night over the PC as it stands at [millis]: its stars, its moon, and now and then a constellation drawn between them. */
    fun sky(millis: Double) {
        val since = frame.since
        val behind = frame.behind
        val hush = frame.hush
        val utc = (millis / 3_600_000.0) % 24.0
        // The zone's hours from Greenwich, from what the clock shows there.
        val offset = ((frame.set.hour - utc + 36.0) % 24.0 - 12.0).toFloat()
        firmament.turn(millis, offset)
        val arrives = eased(since / 3f)
        for (i in 0 until firmament.count) {
            if (!firmament.star(i)) continue
            val x = firmament.x
            val y = firmament.y
            if (x < 0f || x > WIDE || y < 0f) continue
            val over = horizon(x) - y
            if (over < 6f) continue
            val shows = hush.at(x, y) * min(1f, (over - 6f) / 60f) * arrives
            if (shows <= 0f) continue
            val light = firmament.light[i]
            // The air near the horizon makes them flicker the more.
            val flicker = .72f + .28f * sin(frame.clock * (.6 + (i % 7) * .23) + i * 2.39).toFloat() * (if (over < 160f) 1f else .6f)
            val warmth = firmament.warmth[i]
            val color = if (warmth < .35f) mix(ICE, INK, warmth / .35f) else mix(INK, EMBER, (warmth - .35f) / .65f)
            val px = x + frame.set.shiftX
            val py = y + frame.set.shiftY
            behind.box(
                px, py, .4f + .8f * light, .4f + .8f * light, 1.2f,
                color, min(1f, .34f + 1.3f * light) * flicker * shows, soft = 1.8f + 2f * light + 7f * light * light, add = 1f, glow = if (light > .35f) 1.4f else 0f,
            )
            // The brightest carry a cross, as they do through a lens.
            if (light < .72f) continue
            val arm = 26f * (light - .6f) * flicker
            behind.box(px, py, arm, .3f, .3f, color, .5f * shows, soft = 5f, add = 1f)
            behind.box(px, py, .3f, arm, .3f, color, .5f * shows, soft = 5f, add = 1f)
        }
        moonY = -999f
        // Its true hours and its true phase, on an arc that keeps it in the picture and over the clock, as the sun keeps to the horizon.
        firmament.moonAlong?.let { along ->
            val x = 60f + 1160f * along
            moonX = x + frame.set.shiftX
            moonY = horizon(x) + 20f - 352f * sin(along * PI).toFloat() + frame.set.shiftY
            val full = .5f - .5f * cos(firmament.phase * TAU)
            behind.box(moonX, moonY, 6f, 6f, 6f, INK, .30f * full * arrives, soft = 78f, add = 1f, glow = .8f)
        }
        constellation(since)
    }

    /** Draws one constellation at a time: its lines run from star to star, its name comes up, and after a while it fades and another takes its turn. */
    private fun constellation(since: Float) {
        val behind = frame.behind
        val hush = frame.hush
        val atlas = frame.atlas
        if (since < 4f) return
        var shown = figure
        if (shown == null || frame.clock - figureAt > FIGURE_SECONDS + FIGURE_REST) {
            // Any that stands whole over the horizon and mostly clear of the clock, never the same twice running.
            val up = firmament.figures.filter { it !== shown && standing(it) }
            shown = up.getOrNull(if (up.isEmpty()) 0 else frame.random.nextInt(up.size))
            figure = shown
            figureAt = frame.clock
        }
        if (shown == null) return
        val age = (frame.clock - figureAt).toFloat()
        if (age > FIGURE_SECONDS) return
        val fade = min(1f, (FIGURE_SECONDS - age) / 5f)
        val drawn = age / 5f * shown.count
        var left = WIDE
        var right = 0f
        var foot = 0f
        var head = HIGH
        for (i in 0 until shown.count) {
            if (!firmament.end(shown, i, far = false)) continue
            val x0 = firmament.x
            val y0 = firmament.y
            if (!firmament.end(shown, i, far = true)) continue
            left = min(left, min(x0, firmament.x))
            right = max(right, max(x0, firmament.x))
            foot = max(foot, max(y0, firmament.y))
            head = min(head, min(y0, firmament.y))
            val part = (drawn - i).coerceIn(0f, 1f)
            if (part <= 0f) continue
            val dx = (firmament.x - x0) * part
            val dy = (firmament.y - y0) * part
            val length = sqrt(dx * dx + dy * dy)
            // Each line stops short of its stars.
            val half = length / 2 - min(5f, length * .18f)
            val shows = min(hush.at(x0, y0), hush.at(x0 + dx, y0 + dy)).coerceAtLeast(.25f)
            behind.box(x0 + dx * .5f + frame.set.shiftX, y0 + dy * .5f + frame.set.shiftY, half, .45f, .4f, CYAN, .34f * fade * shows, angle = atan2(dy, dx), add = 1f, glow = .5f)
        }
        val named = ((age - 4f) / 2f).coerceIn(0f, 1f) * fade
        if (named <= 0f) return
        val face = FIGURE_FACE
        var x = (left + right) / 2 - atlas.width(face, shown.name, 0, shown.name.length) / 2 + frame.set.shiftX
        // Under the figure, or over it when the horizon is near.
        val base = snapped(if (foot + 44f < horizon(((left + right) / 2).coerceIn(0f, WIDE))) foot + 24f else head - 16f, frame.scale) + frame.set.shiftY
        for (c in shown.name) {
            val cell = atlas.advance(face, c)
            figures.letter(face, c, x, base, cell, CYAN, .62f * named, .4f)
            x += cell
        }
    }

    /** Whether [figure] stands whole over the horizon, on the screen and beside the clock rather than behind it. */
    private fun standing(figure: Firmament.Figure): Boolean {
        for (i in 0 until figure.count) for (far in booleanArrayOf(false, true)) {
            if (!firmament.end(figure, i, far)) return false
            if (firmament.x !in 24f..WIDE - 24f || firmament.y < 16f || firmament.y > horizon(firmament.x) - 34f) return false
            if (firmament.x in 405f..875f && firmament.y in 100f..320f) return false
        }
        return figure.count > 0
    }

    /** The comet of the hour: it crosses Standby's sky in most of a minute, its two tails away from the sun. */
    fun comet(sun: Sun, struckAt: Double) {
        val behind = frame.behind
        val t = ((frame.clock - struckAt) / COMET_SECONDS).toFloat()
        if (t !in 0f..1f) return
        val x = 1_330f - 1_400f * t + frame.set.shiftX
        val y = 210f - 150f * sin(t * PI).toFloat() + 60f * t + frame.set.shiftY
        var ux = x - sun.x
        var uy = y - (horizon(sun.x) - sun.height)
        val length = max(1f, sqrt(ux * ux + uy * uy))
        ux /= length
        uy /= length
        val light = min(1f, min(t, 1f - t) * 8f)
        behind.box(x + ux * 120f, y + uy * 120f, 120f, 1f, 1f, ICE, .75f * light, CYAN, 0f, soft = 7f, angle = atan2(uy, ux), add = 1f, glow = 1.2f)
        // The dust lags behind the gas, and fans.
        for (k in 0 until 5) {
            val angle = atan2(uy, ux) - .10f - .055f * k
            behind.box(x + cos(angle) * 70f, y + sin(angle) * 70f, 70f - 6f * k, 1.5f, 1.5f, EMBER, .26f * light, EMBER, 0f, soft = 9f, angle = angle, add = 1f, glow = .8f)
        }
        behind.spark(x, y, 26f, ICE, .9f * light, glow = 1.6f)
        behind.dot(x, y, 1.8f, INK, light, glow = 1.6f)
    }

    companion object {
        /** The moon's radius, larger than life so its face can be read. */
        const val LUNA_RADIUS = 25f

        /** How long a constellation shows and how long the sky then rests, in seconds, and the face of its name. */
        private const val FIGURE_SECONDS = 34f
        private const val FIGURE_REST = 12f
        private val FIGURE_FACE = Face(R.font.inter_medium, 11f, .34f)
        private const val COMET_SECONDS = 50.0
    }
}
