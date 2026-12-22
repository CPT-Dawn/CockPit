package dev.cptdawn.cockpit

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the tablet feels: which way is down, and a knock on its desk. */
class FeelTest {
    private var tilt = 0f
    private var knock = 0f
    private val feel = Feel(rotation = { 0 }) { tilt, knock ->
        this.tilt = tilt
        this.knock = knock
    }
    private var nanos = 1L

    /** Holds the tablet turned by [degrees] on its stand for [seconds]. */
    private fun rest(degrees: Double, seconds: Double) = repeat((seconds * 50).toInt()) {
        val a = degrees * PI / 180
        feel.sample((9.4 * sin(a)).toFloat(), (9.4 * cos(a)).toFloat(), 2.8f, nanos)
        nanos += 20_000_000
    }

    @Test
    fun uprightOnItsStandItIsLevelAndStill() {
        rest(0.0, 1.0)
        assertEquals(0f, tilt, .001f)
        assertEquals(0f, knock, 0f)
    }

    @Test
    fun turnedItKnowsWhichWayIsDown() {
        rest(0.0, 1.0)
        rest(20.0, 3.0)
        assertEquals((20 * PI / 180).toFloat(), tilt, .01f)
    }

    @Test
    fun aKnockIsFeltOnceAndATypingHandIsNot() {
        rest(0.0, 1.0)
        feel.sample(.2f, 9.5f, 2.9f, nanos)
        assertEquals("typing", 0f, knock, 0f)
        feel.sample(.4f, 9.4f, 5.8f, nanos + 5_000_000)
        assertTrue("a knock, felt as $knock", knock > .3f)
        nanos += 25_000_000
        rest(0.0, .5)
        assertEquals("it passes", 0f, knock, 0f)
    }

    @Test
    fun lyingFlatNoWayAcrossThePictureIsDown() {
        repeat(200) {
            feel.sample(.3f, -.2f, 9.8f, nanos)
            nanos += 20_000_000
        }
        assertEquals(0f, tilt, 0f)
    }
}
