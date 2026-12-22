package dev.cptdawn.cockpit.stage

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.tan

private const val DEGREE = PI / 180

/** Noon on 1 January 2000 in epoch milliseconds: the day the star catalogue and the formulas below count from. */
private const val J2000 = 946_728_000_000L

/**
 * How far north the sky is seen from, in degrees. The PC tells its zone and no more, so the
 * longitude follows from that (see [Firmament.turn]) and the latitude is this one, from which
 * both Orion and the Plough are seen.
 */
private const val NORTH = 20.0

/** The height Standby looks up at, in degrees, facing south, so what rises comes up at the left and sets at the right, as its sun does. */
private const val LOOKS_UP = 50.0

/** How wide the sky is drawn: the pixels a stereographic projection gives twice the tangent of half an angle, and the row it looks at. */
private const val SPREAD = 560f
private const val MIDDLE_X = 640f
private const val MIDDLE_Y = 140f

/**
 * The real sky over the PC: the stars down to the fourth magnitude, the constellations and the moon,
 * where they stand at a given moment. [turn] it to the moment, then ask where anything stands.
 */
class Firmament(lines: Sequence<String>) {
    /** The stars: where each stands on the sphere, how bright it is (0 to 1) and how blue to red (0 to 1). */
    val count: Int
    private val directions: FloatArray
    val light: FloatArray
    val warmth: FloatArray

    /** A constellation: its [name] and its figure's lines, each from one point to the next, as directions two by two. */
    class Figure(val name: String, internal val lines: FloatArray) {
        val count: Int get() = lines.size / 6
    }

    val figures: List<Figure>

    init {
        val stars = ArrayList<FloatArray>()
        val made = ArrayList<Figure>()
        for (line in lines) {
            if (line.startsWith("s ")) {
                val (right, up, magnitude, colour) = line.substring(2).split(' ').map { it.toInt() }
                val at = direction(right / 100.0, up / 100.0)
                stars += floatArrayOf(at[0], at[1], at[2], ((46 - magnitude) / 50f).coerceIn(.02f, 1f), ((colour + 20) / 180f).coerceIn(0f, 1f))
            } else if (line.startsWith("c ")) {
                val parts = line.substring(2).split('|')
                val ends = ArrayList<Float>()
                for (run in parts.drop(1)) {
                    val points = run.split(' ').map { it.toInt() / 100.0 }.chunked(2) { (right, up) -> direction(right, up) }
                    for ((a, b) in points.zipWithNext()) ends += a.toList() + b.toList()
                }
                made += Figure(parts[0], ends.toFloatArray())
            }
        }
        count = stars.size
        directions = FloatArray(count * 3) { stars[it / 3][it % 3] }
        light = FloatArray(count) { stars[it][3] }
        warmth = FloatArray(count) { stars[it][4] }
        figures = made
    }

    /** Where the last point asked for stands on the screen, in design pixels. */
    var x = 0f
        private set
    var y = 0f
        private set

    /** From the catalogue's axes to the screen's: right, up and ahead. */
    private val view = FloatArray(9)

    /** The Milky Way: which way the pole of its plane and its heart lie, as the screen's right, up and ahead. */
    val pole = FloatArray(3)
    val heart = FloatArray(3)

    /** How far round the moon is from the sun: 0 new, .5 full, up to 1; and how far through its way over the sky, 0 as it rises to 1 as it sets, or null while it is down. */
    var phase = 0f
        private set
    var moonAlong: Float? = null
        private set

    /** Turns the sky to [millis] (epoch), over a zone [offsetHours] east of Greenwich: a zone's hour is a twenty-fourth of the way round. */
    fun turn(millis: Double, offsetHours: Float) {
        val days = (millis - J2000) / 86_400_000.0
        val star = (280.46062 + 360.98564737 * days + offsetHours * 15.0) * DEGREE
        val cs = cos(star)
        val ss = sin(star)
        val cn = cos(NORTH * DEGREE)
        val sn = sin(NORTH * DEGREE)
        // The rows are east, north and up over the horizon.
        val east = doubleArrayOf(-ss, cs, 0.0)
        val north = doubleArrayOf(-sn * cs, -sn * ss, cn)
        val up = doubleArrayOf(cn * cs, cn * ss, sn)
        val ca = cos(LOOKS_UP * DEGREE)
        val sa = sin(LOOKS_UP * DEGREE)
        for (k in 0..2) {
            view[k] = (-east[k]).toFloat()
            view[3 + k] = (sa * north[k] + ca * up[k]).toFloat()
            view[6 + k] = (-ca * north[k] + sa * up[k]).toFloat()
        }
        toScreen(GALAXY_POLE, pole)
        toScreen(GALAXY_HEART, heart)
        moon(days, star)
    }

    private fun toScreen(from: FloatArray, to: FloatArray) {
        for (k in 0..2) to[k] = view[k * 3] * from[0] + view[k * 3 + 1] * from[1] + view[k * 3 + 2] * from[2]
    }

    /** The moon by the main terms of its motion, within a degree or two. */
    private fun moon(days: Double, star: Double) {
        val sunRound = (357.528 + .9856003 * days) * DEGREE
        val sun = 280.460 + .9856474 * days + 1.915 * sin(sunRound) + .020 * sin(2 * sunRound)
        val round = (134.963 + 13.064993 * days) * DEGREE
        val apart = (297.850 + 12.190749 * days) * DEGREE
        val height = (93.272 + 13.229350 * days) * DEGREE
        val along = 218.316 + 13.176396 * days + 6.289 * sin(round) - 1.274 * sin(round - 2 * apart) + .658 * sin(2 * apart) - .186 * sin(sunRound)
        val off = 5.128 * sin(height) * DEGREE
        phase = ((((along - sun) % 360) + 360) % 360 / 360).toFloat()
        val tilt = 23.439 * DEGREE
        val a = along * DEGREE
        val right = atan2(cos(tilt) * cos(off) * sin(a) - sin(tilt) * sin(off), cos(off) * cos(a))
        val up = asin(sin(tilt) * cos(off) * sin(a) + cos(tilt) * sin(off))
        // The angle it has gone since it stood in the south, and the one it rises and sets at.
        val gone = ((star - right) / PI + 1.0).let { (it - 2 * floor(it / 2)) - 1.0 } * PI
        val sets = acos((-tan(NORTH * DEGREE) * tan(up)).coerceIn(-1.0, 1.0))
        moonAlong = if (abs(gone) < sets) ((gone / sets + 1) / 2).toFloat() else null
    }

    /** Finds star [i] on the screen, into [x] and [y]; false when it is out of sight behind. */
    fun star(i: Int): Boolean = find(directions, i * 3)

    /** Finds one end of the line [i] of [figure]: the first, or the second with [far]. */
    fun end(figure: Figure, i: Int, far: Boolean): Boolean = find(figure.lines, i * 6 + if (far) 3 else 0)

    private fun find(from: FloatArray, at: Int): Boolean {
        val a = from[at]
        val b = from[at + 1]
        val c = from[at + 2]
        val ahead = view[6] * a + view[7] * b + view[8] * c
        if (ahead < -.35f) return false
        val scale = SPREAD / (1f + ahead)
        x = MIDDLE_X + (view[0] * a + view[1] * b + view[2] * c) * scale
        y = MIDDLE_Y - (view[3] * a + view[4] * b + view[5] * c) * scale
        return true
    }

    companion object {
        /** What the shader needs to look back from a pixel to a direction. */
        const val SPREADS = SPREAD
        const val LOOKS_AT_X = MIDDLE_X
        const val LOOKS_AT_Y = MIDDLE_Y

        private val GALAXY_POLE = direction(192.86, 27.13)
        private val GALAXY_HEART = direction(266.42, -29.01)

        private fun direction(right: Double, up: Double): FloatArray =
            floatArrayOf((cos(up * DEGREE) * cos(right * DEGREE)).toFloat(), (cos(up * DEGREE) * sin(right * DEGREE)).toFloat(), sin(up * DEGREE).toFloat())
    }
}
