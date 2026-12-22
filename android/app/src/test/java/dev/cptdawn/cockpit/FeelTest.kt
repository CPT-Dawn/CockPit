package dev.cptdawn.cockpit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the tablet feels: a knock on its desk. */
class FeelTest {
    private var knock = 0f
    private val feel = Feel { knock = it }
    private var nanos = 1L

    /** Leaves the tablet alone on its stand for [seconds]. */
    private fun rest(seconds: Double) = repeat((seconds * 50).toInt()) {
        feel.sample(0f, 9.4f, 2.8f, nanos)
        nanos += 20_000_000
    }

    @Test
    fun onItsStandItIsStill() {
        rest(1.0)
        assertEquals(0f, knock, 0f)
    }

    @Test
    fun aKnockIsFeltOnceAndATypingHandIsNot() {
        rest(1.0)
        feel.sample(.2f, 9.5f, 2.9f, nanos)
        assertEquals("typing", 0f, knock, 0f)
        feel.sample(.4f, 9.4f, 5.8f, nanos + 5_000_000)
        assertTrue("a knock, felt as $knock", knock > .3f)
        nanos += 25_000_000
        rest(.5)
        assertEquals("it passes", 0f, knock, 0f)
    }

    @Test
    fun laidDownAnotherWayItIsStillAgain() {
        rest(1.0)
        repeat(200) {
            feel.sample(.3f, -.2f, 9.8f, nanos)
            nanos += 20_000_000
        }
        assertEquals(0f, knock, 0f)
    }
}
