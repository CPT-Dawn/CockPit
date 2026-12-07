package dev.cptdawn.cockpit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GlideTest {
    private fun Glide.run(seconds: Float, frame: Float = 1f / 60) {
        var left = seconds
        while (left > 0f) {
            step(minOf(frame, left))
            left -= frame
        }
    }

    @Test
    fun aGlideEasesToItsNewTargetWithoutJumpingOrOvershooting() {
        val glide = Glide(dampingRatio = 1f, stiffness = 120f)
        glide.aim(1f)
        assertEquals("a new target does not move the value by itself", 0f, glide.value)
        var highest = 0f
        repeat(30) {
            glide.run(1f / 60)
            highest = maxOf(highest, glide.value)
        }
        assertTrue("half a second in it is most of the way: ${glide.value}", glide.value in 0.9f..1f)
        glide.run(1.5f)
        assertEquals(1f, glide.value, 1e-3f)
        assertTrue("a critically damped glide never passes its target", highest <= 1f)
    }

    @Test
    fun aNewTargetMidFlightCarriesTheMotionOnInsteadOfRestarting() {
        val glide = Glide(dampingRatio = 1f, stiffness = 120f)
        glide.aim(1f)
        glide.run(0.1f)
        val before = glide.value
        val speed = glide.velocity
        assertTrue("it is moving: $speed", speed > 1f)
        glide.aim(2f)
        assertEquals("aiming keeps the velocity", speed, glide.velocity)
        glide.run(1f / 60)
        // The next frame moves on at about the same speed: no stall, no jump.
        assertEquals(speed / 60, glide.value - before, speed / 60 * 0.25f)
    }

    @Test
    fun aTimedGlideArrivesAsItsSpanEndsAndARetargetCarriesItsSpeedWithoutPassingTheTarget() {
        val glide = Glide()
        glide.aim(1f, over = 2f)
        glide.run(1f)
        assertEquals("half way at half the span", 0.5f, glide.value, 0.02f)
        val speed = glide.velocity
        val before = glide.value
        // A farther target mid-flight: the motion goes on at its speed, with no stall or jump.
        glide.aim(1.5f, over = 2f)
        glide.run(1f / 60)
        assertEquals(speed / 60, glide.value - before, speed / 60 * 0.25f)
        // A nearer one: it slows to land on it, never passing it on the way.
        glide.aim(0.9f, over = 2f)
        var highest = 0f
        repeat(150) {
            glide.run(1f / 60)
            highest = maxOf(highest, glide.value)
        }
        assertTrue("it never passes its target: $highest", highest <= 0.9f + 1e-4f)
        assertEquals(0.9f, glide.value)
        assertEquals(0f, glide.velocity)
    }

    @Test
    fun aDelayedAimWaitsItsTurn() {
        val glide = Glide()
        glide.aim(1f, delaySeconds = 0.1f)
        glide.run(0.05f)
        assertEquals(0f, glide.value)
        glide.run(0.2f)
        assertTrue(glide.value > 0f)
        assertEquals(1f, glide.target)
    }
}
