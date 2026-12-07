package dev.cptdawn.cockpit

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A value that glides toward its target: the motion of a needle, bar or segment between
 * Snapshots. Aimed [over] a span of time it eases there along a smooth curve and arrives exactly
 * when the span ends; aimed without one it springs there. The panel's frame clock steps every
 * glide once a frame, so a new target mid-flight carries the velocity on and nothing restarts or
 * stutters. The spring's mass is 1; [dampingRatio] 1 is critical (no overshoot), below 1 it
 * overshoots a little.
 */
class Glide(private val dampingRatio: Float = 1f, private val stiffness: Float = 120f, initial: Float = 0f) {
    init {
        require(dampingRatio in 0.1f..1f) { "dampingRatio must be in 0.1..1" }
        require(stiffness > 0f) { "stiffness must be positive" }
    }

    var value = initial
        private set

    /** Units a second; drawn as glow on a moving bar head. */
    var velocity = 0f
        private set

    /** Where the glide heads: the last aim, also while its delay runs. */
    var target = initial
        private set

    /** What the motion pursues now; [target] once any delay is over. */
    private var goal = initial
    private var wait = 0f

    /** The span the next ease takes, once any delay is over; 0 springs instead. */
    private var span = 0f

    /** The ease under way: where and how fast it set off, how long it takes and has run; [easeFor] 0 when none is. */
    private var easeFrom = initial
    private var easeSlope = 0f
    private var easeFor = 0f
    private var eased = 0f

    /** True until the glide has come to rest on its target. */
    val moving: Boolean get() = value != target || velocity != 0f

    /**
     * Heads for [target], after [delaySeconds] (a ripple's stagger), arriving [over] seconds after
     * it sets off, or springing there when [over] is 0. The value moves only as frames step it.
     */
    fun aim(target: Float, delaySeconds: Float = 0f, over: Float = 0f) {
        this.target = target
        span = over.coerceAtLeast(0f)
        if (delaySeconds <= 0f) {
            wait = 0f
            setOff()
        } else {
            wait = delaySeconds
        }
    }

    /** Starts for [target] from where the value is now, at the speed it has. */
    private fun setOff() {
        goal = target
        easeFor = span
        eased = 0f
        if (span <= 0f) return
        easeFrom = value
        // The speed it carries, but never so much that it would pass the target on the way there.
        val rise = goal - value
        val slope = velocity * span
        easeSlope = if (slope * rise > 0f && abs(slope) > 3 * abs(rise)) 3 * rise else slope
    }

    /** Jumps to [value] at rest. */
    fun snap(value: Float) {
        this.value = value
        target = value
        goal = value
        velocity = 0f
        wait = 0f
        easeFor = 0f
    }

    /** Advances the motion by [seconds] of frame time. */
    fun step(seconds: Float) {
        if (seconds <= 0f) return
        var left = seconds
        if (wait > 0f) {
            // The motion before the delay runs on until the delay is over, then sets off.
            val before = minOf(wait, left)
            advance(before)
            wait -= before
            left -= before
            if (wait > 0f) return
            wait = 0f
            setOff()
        }
        advance(left)
    }

    private fun advance(seconds: Float) {
        if (seconds <= 0f) return
        if (easeFor > 0f) ease(seconds) else spring(seconds)
    }

    /** A cubic from where the ease set off, at the speed it had, to the goal at rest when its span ends. */
    private fun ease(seconds: Float) {
        eased += seconds
        val s = eased / easeFor
        if (s >= 1f) {
            value = goal
            velocity = 0f
            easeFor = 0f
            return
        }
        val s2 = s * s
        val s3 = s2 * s
        val rise = goal - easeFrom
        value = easeFrom + easeSlope * (s3 - 2 * s2 + s) + rise * (3 * s2 - 2 * s3)
        velocity = (easeSlope * (3 * s2 - 4 * s + 1) + rise * (6 * s - 6 * s2)) / easeFor
    }

    private fun spring(seconds: Float) {
        val x0 = value - goal
        val v0 = velocity
        val scale = maxOf(abs(goal), abs(value), 1e-3f)
        if (abs(x0) < scale * 1e-5f && abs(v0) < scale * 1e-4f) {
            value = goal
            velocity = 0f
            return
        }
        val w = sqrt(stiffness)
        val t = seconds
        val x: Float
        val v: Float
        if (dampingRatio >= 1f) {
            val b = v0 + w * x0
            val e = exp(-w * t)
            x = (x0 + b * t) * e
            v = (v0 - w * b * t) * e
        } else {
            val z = dampingRatio
            val wd = w * sqrt(1f - z * z)
            val e = exp(-z * w * t)
            val c = cos(wd * t)
            val s = sin(wd * t)
            val b = (v0 + z * w * x0) / wd
            x = e * (x0 * c + b * s)
            v = e * (-z * w * (x0 * c + b * s) + wd * (b * c - x0 * s))
        }
        value = goal + x
        velocity = v
    }
}
