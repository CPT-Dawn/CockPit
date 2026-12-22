package dev.cptdawn.cockpit.stage

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The gas the sky is made of: a real flow, solved on a grid of [wide] by [high] cells over the
 * 1280 x 800 of the design. What moves through it pushes it, and it swirls, parts round what is
 * solid and settles by itself. It carries two things along: how far each place has been dragged
 * from home ([DRIFT]), by which the nebula's clouds are bent, and coloured light ([INK]).
 *
 * After Stam's "Stable Fluids": each step pushes, makes the flow keep its volume, then carries
 * everything along it, which stays calm however hard it is pushed. Positions and speeds come in
 * as design pixels and pixels a second. Not thread-safe: see [GasEngine].
 */
internal class Gas {
    val wide = 112
    val high = 70
    private val cell = 1280f / wide
    private val count = wide * high

    /** Everything a cell holds, side by side, so carrying it along reads memory once: speed, drift, ink. */
    private var state = FloatArray(count * HELD)
    private var next = FloatArray(count * HELD)
    private val pressure = FloatArray(count)
    private val divergence = FloatArray(count)
    private val curl = FloatArray(count)
    private val solid = BooleanArray(count)

    /** Whether a row, or one beside it, meets a body: the others are solved the short way. */
    private val bodied = BooleanArray(high)
    private var time = 0f

    /** Pushes the gas round ([x], [y]), [reach] wide, by ([vx], [vy]), and lights it by a colour. */
    fun push(x: Float, y: Float, vx: Float, vy: Float, reach: Float, red: Float = 0f, green: Float = 0f, blue: Float = 0f) =
        around(x, y, reach) { i, share, _, _ ->
            state[i] += vx / cell * share
            state[i + 1] += vy / cell * share
            state[i + INK] += red * share
            state[i + INK + 1] += green * share
            state[i + INK + 2] += blue * share
        }

    /** Blows the gas away from ([x], [y]) on every side, hardest at [reach] / 2 from it. */
    fun burst(x: Float, y: Float, speed: Float, reach: Float) =
        around(x, y, reach) { i, share, dx, dy ->
            val r = max(1e-3f, sqrt(dx * dx + dy * dy))
            state[i] += dx / r * speed / cell * share
            state[i + 1] += dy / r * speed / cell * share
        }

    /** Draws the gas in towards ([x], [y]) by [pull] and round it by [spin], both in pixels a second. */
    fun well(x: Float, y: Float, pull: Float, spin: Float, reach: Float) =
        around(x, y, reach) { i, share, dx, dy ->
            val r = max(1f, sqrt(dx * dx + dy * dy))
            state[i] += (-dx * pull + -dy * spin) / r / cell * share
            state[i + 1] += (-dy * pull + dx * spin) / r / cell * share
        }

    /** Each cell within [reach] * 1.6 of a point, with its share, 1 at the point and falling off as a bell, and how far off it lies in cells. */
    private inline fun around(x: Float, y: Float, reach: Float, act: (Int, Float, Float, Float) -> Unit) {
        val cx = x / cell - .5f
        val cy = y / cell - .5f
        val r = max(reach / cell, .7f)
        for (iy in max(1, (cy - r * 1.6f).toInt())..min(high - 2, (cy + r * 1.6f).toInt() + 1)) {
            for (ix in max(1, (cx - r * 1.6f).toInt())..min(wide - 2, (cx + r * 1.6f).toInt() + 1)) {
                val i = iy * wide + ix
                if (solid[i]) continue
                val dx = ix - cx
                val dy = iy - cy
                val share = exp(-(dx * dx + dy * dy) / (r * r) * 2f)
                act(i * HELD, share, dx, dy)
            }
        }
    }

    /** Makes round bodies solid, each three floats (x, y, radius), in place of the ones before: the gas parts round them. */
    fun bodies(circles: FloatArray) {
        for (iy in 0 until high) for (ix in 0 until wide) {
            var within = false
            for (k in 0 until circles.size / 3) {
                val dx = (ix + .5f) * cell - circles[k * 3]
                val dy = (iy + .5f) * cell - circles[k * 3 + 1]
                within = within || dx * dx + dy * dy < circles[k * 3 + 2] * circles[k * 3 + 2]
            }
            solid[iy * wide + ix] = within
        }
        for (iy in 0 until high) bodied[iy] = (max(0, iy - 1)..min(high - 1, iy + 1)).any { row -> (0 until wide).any { solid[row * wide + it] } }
    }

    fun step(seconds: Float) {
        val dt = min(seconds, .07f)
        time += dt
        stir(dt)
        swirl(dt)
        settle()
        carry(dt)
    }

    /** Slow broad currents, so the gas is never quite still. */
    private fun stir(dt: Float) {
        val a = CURRENT / cell * dt
        val t = time * .11f
        for (iy in 1 until high - 1) {
            val y = iy * 7.1f / high
            val across = a * (sin(y + t) + .6f * sin(y * 2.3f - t * 1.7f))
            for (ix in 1 until wide - 1) {
                val i = (iy * wide + ix) * HELD
                state[i] += across
            }
        }
        for (ix in 1 until wide - 1) {
            val x = ix * 9.7f / wide
            val down = a * .8f * (cos(x - t * 1.3f) + .6f * sin(x * 1.9f + t))
            for (iy in 1 until high - 1) state[(iy * wide + ix) * HELD + 1] += down
        }
    }

    /** Gives back the small swirls the grid smooths away. */
    private fun swirl(dt: Float) {
        val s = state
        for (iy in 1 until high - 1) for (ix in 1 until wide - 1) {
            val c = iy * wide + ix
            curl[c] = .5f * (s[(c + 1) * HELD + 1] - s[(c - 1) * HELD + 1] - s[(c + wide) * HELD] + s[(c - wide) * HELD])
        }
        for (iy in 2 until high - 2) for (ix in 2 until wide - 2) {
            val c = iy * wide + ix
            val gx = .5f * (abs(curl[c + 1]) - abs(curl[c - 1]))
            val gy = .5f * (abs(curl[c + wide]) - abs(curl[c - wide]))
            val length = sqrt(gx * gx + gy * gy)
            if (length < 1e-4f) continue
            val push = SWIRL * curl[c] * dt / length
            s[c * HELD] += gy * push
            s[c * HELD + 1] -= gx * push
        }
    }

    /** Makes the flow keep its volume: solves for the pressure its crowding makes, starting from the last step's, and takes that push off. */
    private fun settle() {
        val s = state
        val p = pressure
        for (iy in 1 until high - 1) for (ix in 1 until wide - 1) {
            val c = iy * wide + ix
            if (solid[c]) {
                s[c * HELD] = 0f
                s[c * HELD + 1] = 0f
            }
        }
        for (iy in 1 until high - 1) for (ix in 1 until wide - 1) {
            val c = iy * wide + ix
            divergence[c] = spread(s, c)
        }
        val solid = solid
        val divergence = divergence
        val wide = wide
        // The edges stay at no pressure, so what blows outward leaves.
        repeat(ROUNDS) {
            for (iy in 1 until high - 1) {
                val row = iy * wide
                if (!bodied[iy]) {
                    var left = p[row]
                    var at = p[row + 1]
                    for (c in row + 1 until row + wide - 1) {
                        val right = p[c + 1]
                        left = at + OVER * ((left + right + p[c - wide] + p[c + wide] - divergence[c]) * .25f - at)
                        p[c] = left
                        at = right
                    }
                } else {
                    for (c in row + 1 until row + wide - 1) {
                        val at = p[c]
                        // A solid neighbour pushes back as hard as it is pushed.
                        val sum = (if (solid[c - 1]) at else p[c - 1]) + (if (solid[c + 1]) at else p[c + 1]) +
                            (if (solid[c - wide]) at else p[c - wide]) + (if (solid[c + wide]) at else p[c + wide])
                        p[c] = at + OVER * ((sum - divergence[c]) * .25f - at)
                    }
                }
            }
        }
        for (iy in 1 until high - 1) for (ix in 1 until wide - 1) {
            val c = iy * wide + ix
            if (solid[c]) continue
            val at = p[c]
            s[c * HELD] -= .5f * ((if (solid[c + 1]) at else p[c + 1]) - (if (solid[c - 1]) at else p[c - 1]))
            s[c * HELD + 1] -= .5f * ((if (solid[c + wide]) at else p[c + wide]) - (if (solid[c - wide]) at else p[c - wide]))
        }
    }

    /** How much more flows out of cell [c] of [s] than into it. */
    @Suppress("NOTHING_TO_INLINE")
    private inline fun spread(s: FloatArray, c: Int): Float =
        .5f * (s[(c + 1) * HELD] - s[(c - 1) * HELD] + s[(c + wide) * HELD + 1] - s[(c - wide) * HELD + 1])

    /** Carries everything along the flow, and lets it fade. */
    private fun carry(dt: Float) {
        val s = state
        val to = next
        val slows = exp(-dt / SPEED_LASTS)
        val home = exp(-dt / DRIFT_LASTS)
        val fades = exp(-dt / INK_LASTS)
        val right = wide - 1.001f
        val foot = high - 1.001f
        for (iy in 0 until high) for (ix in 0 until wide) {
            // The rim takes what its neighbour inside has, so nothing piles up at the edge.
            val o = (iy * wide + ix) * HELD
            val i = (iy.coerceIn(1, high - 2) * wide + ix.coerceIn(1, wide - 2)) * HELD
            val u = s[i] * dt
            val v = s[i + 1] * dt
            val x = min(max(ix - u, 0f), right)
            val y = min(max(iy - v, 0f), foot)
            val x0 = x.toInt()
            val y0 = y.toInt()
            val fx = x - x0
            val fy = y - y0
            val a = (y0 * wide + x0) * HELD
            val b = a + HELD
            val c = a + wide * HELD
            val d = c + HELD
            val wa = (1 - fx) * (1 - fy)
            val wb = fx * (1 - fy)
            val wc = (1 - fx) * fy
            val wd = fx * fy
            to[o] = (s[a] * wa + s[b] * wb + s[c] * wc + s[d] * wd) * slows
            to[o + 1] = (s[a + 1] * wa + s[b + 1] * wb + s[c + 1] * wc + s[d + 1] * wd) * slows
            to[o + 2] = (s[a + 2] * wa + s[b + 2] * wb + s[c + 2] * wc + s[d + 2] * wd - u) * home
            to[o + 3] = (s[a + 3] * wa + s[b + 3] * wb + s[c + 3] * wc + s[d + 3] * wd - v) * home
            to[o + 4] = min(MOST_INK, (s[a + 4] * wa + s[b + 4] * wb + s[c + 4] * wc + s[d + 4] * wd) * fades)
            to[o + 5] = min(MOST_INK, (s[a + 5] * wa + s[b + 5] * wb + s[c + 5] * wc + s[d + 5] * wd) * fades)
            to[o + 6] = min(MOST_INK, (s[a + 6] * wa + s[b + 6] * wb + s[c + 6] * wc + s[d + 6] * wd) * fades)
        }
        state = to
        next = s
    }

    /** Writes each cell's drift, in design pixels, and its ink, row by row from the top. */
    fun copyTo(drift: FloatArray, ink: FloatArray) {
        for (c in 0 until count) {
            drift[c * 2] = state[c * HELD + DRIFT] * cell
            drift[c * 2 + 1] = state[c * HELD + DRIFT + 1] * cell
            ink[c * 3] = state[c * HELD + INK]
            ink[c * 3 + 1] = state[c * HELD + INK + 1]
            ink[c * 3 + 2] = state[c * HELD + INK + 2]
        }
    }

    /** What the cell at ([x], [y]) holds: [part] 0 and 1 its speed in pixels a second, [DRIFT] on its drift in pixels, [INK] on its light. For the tests. */
    fun at(x: Float, y: Float, part: Int): Float =
        state[((y / cell).toInt().coerceIn(0, high - 1) * wide + (x / cell).toInt().coerceIn(0, wide - 1)) * HELD + part] * if (part < INK) cell else 1f

    /** How far the flow is from keeping its volume, the mean over the cells: 0 would be perfect. For the tests. */
    fun leak(): Float {
        var sum = 0f
        for (iy in 2 until high - 2) for (ix in 2 until wide - 2) {
            sum += abs(spread(state, iy * wide + ix))
        }
        return sum / count
    }

    companion object {
        const val DRIFT = 2
        const val INK = 4
        private const val HELD = 7

        /** Rounds of the pressure's solving in a step, and how far each overshoots to get there sooner. */
        private const val ROUNDS = 9
        private const val OVER = 1.6f

        /** How hard the broad currents pull, in pixels a second each second, and how much of the small swirls comes back. */
        private const val CURRENT = 7f
        private const val SWIRL = 5f

        /** How long a push, a drag from home and a light last, in seconds: each falls to a third in that time. */
        private const val SPEED_LASTS = 3.2f
        private const val DRIFT_LASTS = 6f
        private const val INK_LASTS = 3.4f

        /** The most light a cell holds in each colour. */
        const val MOST_INK = 1.5f
    }
}
