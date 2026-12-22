package dev.cptdawn.cockpit.stage

import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The surface of Memory's ocean: a wave equation on a row of columns from one side of the glass
 * (x of -1) to the other (1). Waves run both ways, come back off the glass and die down in about
 * three seconds, and the water's volume stays the same. A crest thrown up fast enough lets go of
 * droplets, which fall back and strike rings of their own. Lengths are shares of the world's
 * radius, heights count upward from the resting level, and [random] scatters the droplets.
 */
internal class Sea(private val random: Random = Random(17L)) {
    /** A droplet in the air: where it is, how large its radius is, and how fast it flies across and up, a second. */
    class Drop(var x: Float, var y: Float, val size: Float, var across: Float, var up: Float)

    /** The surface as it shows, the idle swell included: a height for each column, from the left. */
    val heights = FloatArray(COLUMNS)

    private val flying = ArrayList<Drop>(MOST_DROPS)

    /** The droplets in the air. */
    val drops: List<Drop> get() = flying

    /** Each column's height without the swell, and how fast it rises. */
    private val high = FloatArray(COLUMNS)
    private val rise = FloatArray(COLUMNS)
    private val push = FloatArray(COLUMNS)

    /** The time not yet stepped, the time the swell has run, and how long until a crest may throw again, in seconds. */
    private var left = 0f
    private var swelled = 0.0
    private var rests = 0f

    /**
     * Pushes the surface down at [at], as [hard] as 0 to 1, over about [width] to either side. What
     * it displaces runs out both ways as a crest with a trough behind it, so the edges climb first.
     */
    fun strike(at: Float, hard: Float, width: Float) {
        if (at.isNaN() || hard.isNaN() || width.isNaN()) return
        val wide = width.coerceIn(NARROWEST, 1f)
        val middle = at.coerceIn(-1f, 1f)
        // A narrow blow must fall faster to send out as high a crest.
        val fast = hard.coerceIn(0f, 1f) * STRUCK * 2f * SPEED / (wide * exp(-.5f))
        for (i in 0 until COLUMNS) {
            val off = (placeOf(i) - middle) / wide
            rise[i] -= fast * (1f - off * off) * exp(-off * off / 2f)
        }
        level(rise)
    }

    /** Lifts the middle against the rims, as [hard] as 0 to 1, or drops it below zero: the water then sloshes up and down. */
    fun heave(hard: Float) = slosh(2, -hard, HEAVED)

    /** Throws the water to the right, as [hard] as 0 to 1, or to the left below zero: it then swings from side to side. */
    fun sway(hard: Float) = slosh(1, -hard, SWAYED)

    /** Starts the standing wave of [halves] half waves across the glass: it would rise by [most] if nothing damped it. */
    private fun slosh(halves: Int, hard: Float, most: Float) {
        if (hard.isNaN()) return
        val fast = hard.coerceIn(-1f, 1f) * most * SPEED * halves * PI.toFloat() / 2f
        for (i in 0 until COLUMNS) rise[i] += fast * standing(halves, i)
    }

    /** Moves the sea on by [seconds]. */
    fun step(seconds: Float) {
        if (!(seconds > 0f)) return
        val passed = min(seconds, LONGEST)
        left += passed
        while (left >= STEP) {
            wave()
            left -= STEP
        }
        swelled += passed
        show()
        fly(passed)
        spray(passed)
    }

    /** The surface's height at [x], between its columns. */
    fun heightAt(x: Float): Float {
        val s = ((x + 1f) * COLUMNS / 2f - .5f).coerceIn(0f, COLUMNS - 1f)
        val i = min(s.toInt(), COLUMNS - 2)
        return heights[i] + (heights[i + 1] - heights[i]) * (s - i)
    }

    /** One fixed step: each column is pulled toward its neighbours, and past the glass stands a mirror of the last one. */
    private fun wave() {
        hold(rise, FASTEST)
        for (i in 0 until COLUMNS) {
            val before = max(i - 1, 0)
            val after = min(i + 1, COLUMNS - 1)
            val bend = high[before] + high[after] - 2f * high[i]
            val shear = rise[before] + rise[after] - 2f * rise[i]
            push[i] = (SPEED * SPEED * bend + THICK * shear) / (APART * APART) - DRAG * rise[i]
        }
        for (i in 0 until COLUMNS) {
            rise[i] += push[i] * STEP
            high[i] += rise[i] * STEP
        }
        level(rise)
        level(high)
        hold(high, HIGHEST)
    }

    /** Takes the mean off [of], so no rounding adds or loses water. */
    private fun level(of: FloatArray) {
        var sum = 0f
        for (value in of) sum += value
        val mean = sum / COLUMNS
        for (i in of.indices) of[i] -= mean
    }

    /** Shrinks the whole of [of] until nothing in it passes [most]: unlike a cut at the peaks, that keeps the volume. */
    private fun hold(of: FloatArray, most: Float) {
        var peak = 0f
        for (value in of) peak = max(peak, abs(value))
        if (peak <= most) return
        for (i in of.indices) of[i] *= most / peak
    }

    /** Writes what shows: the waves, carried on by the time not yet stepped, over a slow swell of standing waves that hold no volume. */
    private fun show() {
        val a = SWELL * sin(swelled * 1.15).toFloat()
        val b = SWELL * .8f * sin(swelled * 1.7 + 1.0).toFloat()
        val c = SWELL * .5f * sin(swelled * 2.6 + 2.0).toFloat()
        for (i in 0 until COLUMNS) {
            heights[i] = high[i] + rise[i] * left + a * standing(2, i) + b * standing(3, i) + c * standing(5, i)
        }
        hold(heights, HIGHEST)
    }

    /** Flies the droplets on: they bounce off the glass, and one that falls into the sea strikes a ring. */
    private fun fly(seconds: Float) {
        for (i in flying.indices.reversed()) {
            val drop = flying[i]
            drop.x += drop.across * seconds
            drop.y += (drop.up - GRAVITY * seconds / 2f) * seconds
            drop.up -= GRAVITY * seconds
            if (abs(drop.x) > 1f) {
                drop.x = if (drop.x > 0f) 1f else -1f
                drop.across *= -.5f
            }
            if (drop.up >= 0f || drop.y > heightAt(drop.x)) continue
            strike(drop.x, RING * drop.size / LARGEST, NARROWEST)
            flying.removeAt(i)
        }
    }

    /** Lets droplets go where the water stands high and rises fastest. */
    private fun spray(seconds: Float) {
        rests -= seconds
        if (rests > 0f) return
        for (i in 0 until COLUMNS) {
            val fast = rise[i]
            if (fast < THROWS || high[i] < CREST) continue
            if (fast < rise[max(i - 1, 0)] || fast < rise[min(i + 1, COLUMNS - 1)]) continue
            repeat(1 + random.nextInt(3)) {
                if (flying.size >= MOST_DROPS) return
                val size = LARGEST * (.4f + .6f * random.nextFloat())
                val up = min(fast * (.6f + .5f * random.nextFloat()), FLUNG)
                flying += Drop(placeOf(i), heights[i], size, (random.nextFloat() - .5f) * SCATTER, up)
            }
            rests = RESTS
        }
    }

    companion object {
        /** How many columns the surface has: four to a vector, the shader reads twelve vectors. */
        const val COLUMNS = 48

        /** The most droplets in the air at once. */
        const val MOST_DROPS = 24

        /** How far apart two columns stand. */
        private const val APART = 2f / COLUMNS

        /** One step, in seconds: a wave crosses about half a column in it, and past a whole one the sum would blow up. */
        private const val STEP = 1f / 120f

        /** The longest pause it catches up on, in seconds. */
        private const val LONGEST = .1f

        /** How fast a wave runs, in radii a second: from side to side in under a second. */
        private const val SPEED = 2.4f

        /** How much of its speed the water loses a second, and how much it smooths, in square radii a second, which takes the smallest ripples first. */
        private const val DRAG = 2f
        private const val THICK = .01f

        /** The highest a wave stands, in radii, and the fastest it rises, in radii a second. */
        const val HIGHEST = .5f
        private const val FASTEST = 9f

        /** How high the hardest strike's crests, a heave and a sway stand, in radii. */
        private const val STRUCK = .16f
        private const val HEAVED = .25f
        private const val SWAYED = .30f

        /** The narrowest strike, in radii: less than this falls between the columns. */
        private const val NARROWEST = .07f

        /** The idle swell's height, in radii. */
        private const val SWELL = .010f

        /** How high a crest must stand, in radii, and how fast it must rise, in radii a second, to let droplets go. */
        private const val CREST = .05f
        private const val THROWS = 1f

        /** How long a crest that threw rests, in seconds. */
        private const val RESTS = .06f

        /** The largest droplet's radius, in radii of the world, and how hard it strikes when it falls back. */
        private const val LARGEST = .034f
        private const val RING = .12f

        /** The fastest a droplet leaves, and how widely their ways across differ, in radii a second. */
        private const val FLUNG = 2.2f
        private const val SCATTER = 1.1f

        /** The droplets' fall, in radii a second squared. */
        private const val GRAVITY = 3.6f

        /** Where column [i] stands across the glass. */
        private fun placeOf(i: Int): Float = (i + .5f) * APART - 1f

        /** The standing wave of [halves] half waves at column [i]: 1 at the left glass, and nothing on the whole. */
        private fun standing(halves: Int, i: Int): Float = STANDING[halves][i]

        private val STANDING = Array(6) { halves -> FloatArray(COLUMNS) { cos(PI * halves * (it + .5) / COLUMNS).toFloat() } }
    }
}
