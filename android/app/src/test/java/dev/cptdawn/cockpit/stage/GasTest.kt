package dev.cptdawn.cockpit.stage

import kotlin.math.abs
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The gas behaves as one: it moves where it is pushed, keeps its volume, parts round a body and settles. */
class GasTest {
    private val gas = Gas()

    private fun run(seconds: Float) = repeat((seconds * 30).toInt()) { gas.step(1 / 30f) }

    private fun speed(x: Float, y: Float) = hypot(gas.at(x, y, 0), gas.at(x, y, 1))

    @Test
    fun aPushCarriesLightAndCloudsAlong() {
        gas.push(300f, 400f, 900f, 0f, 60f, red = 1f)
        run(.6f)
        assertTrue("the light has moved right", gas.at(400f, 400f, Gas.INK) > gas.at(200f, 400f, Gas.INK) * 3)
        assertTrue("the clouds come from the left", gas.at(380f, 400f, Gas.DRIFT) < -20f)
    }

    @Test
    fun itKeepsItsVolume() {
        gas.push(640f, 400f, 600f, 300f, 80f)
        gas.step(1 / 30f)
        val crowded = gas.leak()
        run(.5f)
        assertTrue("from $crowded to ${gas.leak()}", gas.leak() < .05f)
    }

    @Test
    fun aPushSwirlsBackRoundBothSides() {
        gas.push(640f, 400f, 900f, 0f, 60f)
        run(.2f)
        assertTrue("forward in the middle", gas.at(640f, 400f, 0) > 100f)
        assertTrue("back above it", gas.at(640f, 280f, 0) < 0f)
        assertTrue("back below it", gas.at(640f, 520f, 0) < 0f)
    }

    @Test
    fun itPartsRoundABody() {
        gas.bodies(floatArrayOf(640f, 400f, 60f))
        repeat(60) {
            gas.push(480f, 400f, 60f, 0f, 60f)
            gas.step(1 / 30f)
        }
        assertEquals("nothing moves inside it", 0f, speed(640f, 400f), 1f)
        assertTrue("it goes up over it", gas.at(590f, 335f, 1) < 0f)
        assertTrue("and down under it", gas.at(590f, 465f, 1) > 0f)
    }

    @Test
    fun aBurstBlowsOutOnEverySide() {
        gas.burst(640f, 400f, 900f, 120f)
        assertTrue(gas.at(720f, 400f, 0) > 0f && gas.at(560f, 400f, 0) < 0f && gas.at(640f, 480f, 1) > 0f && gas.at(640f, 320f, 1) < 0f)
    }

    @Test
    fun aWellDrawsInAndRound() {
        gas.well(640f, 400f, pull = 300f, spin = 500f, reach = 120f)
        assertTrue("in from the right", gas.at(700f, 400f, 0) < 0f)
        assertTrue("and round, down on the right", gas.at(700f, 400f, 1) > 0f)
        assertTrue("up on the left", gas.at(580f, 400f, 1) < 0f)
    }

    @Test
    fun itSettlesAndGoesHome() {
        gas.push(640f, 400f, 2_000f, 500f, 80f, green = 1f)
        run(1f)
        val after = speed(700f, 400f)
        run(40f)
        assertTrue("from $after to ${speed(700f, 400f)}", speed(700f, 400f) < 40f)
        assertTrue("the light has gone", gas.at(700f, 400f, Gas.INK + 1) < .001f)
    }

    @Test
    fun noPushIsTooHard() {
        repeat(90) {
            gas.push(640f, 400f, 90_000f, -90_000f, 100f, 9f, 9f, 9f)
            gas.step(.07f)
        }
        for (y in 5 until 800 step 40) for (x in 5 until 1280 step 40) for (part in 0..6) {
            val held = gas.at(x.toFloat(), y.toFloat(), part)
            assertTrue("part $part at $x, $y is $held", held.isFinite() && (part < Gas.INK || abs(held) <= 1.5f))
        }
    }
}
