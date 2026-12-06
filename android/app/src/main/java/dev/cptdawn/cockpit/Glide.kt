package dev.cptdawn.cockpit

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A value that springs toward its target: the motion of a needle, bar or segment between
 * Snapshots. The panel's frame clock steps every glide once a frame, so a new target mid-flight
 * carries the velocity on and nothing restarts or stutters. Mass is 1; [dampingRatio] 1 is
 * critical (no overshoot), below 1 it overshoots a little.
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

    /** True until the glide has come to rest on its target. */
    val moving: Boolean get() = value != target || velocity != 0f

    /** Heads for [target], after [delaySeconds] (a ripple's stagger); the value moves only as frames step it. */
    fun aim(target: Float, delaySeconds: Float = 0f) {
        this.target = target
        if (delaySeconds <= 0f) {
            goal = target
            wait = 0f
        } else {
            wait = delaySeconds
        }
    }

    /** Jumps to [value] at rest. */
    fun snap(value: Float) {
        this.value = value
        target = value
        goal = value
        velocity = 0f
        wait = 0f
    }

    /** Advances the motion by [seconds] of frame time. */
    fun step(seconds: Float) {
        if (seconds <= 0f) return
        if (wait > 0f) {
            wait -= seconds
            if (wait <= 0f) {
                goal = target
                wait = 0f
            }
        }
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
