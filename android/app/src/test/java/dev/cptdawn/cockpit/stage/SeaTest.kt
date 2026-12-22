package dev.cptdawn.cockpit.stage

import java.util.Random
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Memory's ocean moves as water in a glass does, whatever strikes it. */
class SeaTest {
    private val sea = Sea()

    private fun Sea.run(seconds: Float) = repeat((seconds * 60).toInt()) { step(FRAME) }

    /** How far the surface stands from one that ran as long and was never struck. */
    private fun Sea.waves(seconds: Float): Float {
        val idle = Sea().apply { run(seconds) }
        return heights.indices.maxOf { abs(heights[it] - idle.heights[it]) }
    }

    @Test
    fun leftAloneItSwellsALittle() {
        var most = 0f
        repeat(600) {
            sea.step(FRAME)
            most = maxOf(most, sea.heights.maxOf { abs(it) })
        }
        assertTrue("it swells by $most", most in .008f..(.03f))
        assertTrue("and throws nothing", sea.drops.isEmpty())
    }

    @Test
    fun aStrikeDipsWhereItLandsAndTheEdgesClimb() {
        sea.strike(0f, 1f, .2f)
        sea.run(.09f)
        assertTrue("the middle dips to ${sea.heightAt(0f)}", sea.heightAt(0f) < -.1f)
        var left = 0f
        var right = 0f
        repeat(30) {
            sea.step(FRAME)
            left = maxOf(left, sea.heights.first())
            right = maxOf(right, sea.heights.last())
        }
        assertTrue("the edges climb to $left and $right", left > .15f && right > .15f)
    }

    @Test
    fun ringsRunBothWaysAtOnePace() {
        sea.strike(0f, .5f, .15f)
        repeat(20) {
            sea.step(FRAME)
            for (x in listOf(.2f, .5f, .9f)) assertEquals(sea.heightAt(x) - swell(x, it + 1), sea.heightAt(-x) - swell(-x, it + 1), .002f)
        }
    }

    private fun swell(x: Float, frames: Int): Float = Sea().apply { repeat(frames) { step(FRAME) } }.heightAt(x)

    @Test
    fun aHeaveLiftsTheMiddleAndASwayTheRight() {
        sea.heave(1f)
        sea.run(.12f)
        assertTrue(sea.heightAt(0f) > .1f && sea.heights.first() < -.1f && sea.heights.last() < -.1f)
        val swung = Sea()
        swung.sway(1f)
        swung.run(.25f)
        assertTrue(swung.heights.last() > .1f && swung.heights.first() < -.1f)
    }

    @Test
    fun itSettlesInAboutThreeSeconds() {
        sea.strike(-.3f, 1f, .25f)
        sea.sway(1f)
        sea.run(1f)
        assertTrue("after one second it still moves", sea.waves(1f) > .03f)
        sea.run(2.5f)
        val still = sea.waves(3.5f)
        assertTrue("$still is left", still < .025f)
        assertTrue(sea.drops.isEmpty())
    }

    @Test
    fun aHardCrestThrowsDropletsThatFallBack() {
        sea.strike(.2f, 1f, .18f)
        var most = 0
        repeat(60) {
            sea.step(FRAME)
            most = maxOf(most, sea.drops.size)
        }
        assertTrue("$most droplets", most in 2..Sea.MOST_DROPS)
        sea.run(3f)
        assertEquals(0, sea.drops.size)
    }

    @Test
    fun aSoftTouchThrowsNone() {
        sea.strike(0f, .2f, .3f)
        repeat(120) {
            sea.step(FRAME)
            assertTrue(sea.drops.isEmpty())
        }
    }

    @Test
    fun oneSeedOneSea() {
        val other = Sea()
        for (one in listOf(sea, other)) {
            one.strike(.1f, 1f, .2f)
            one.run(.6f)
        }
        assertTrue(sea.drops.isNotEmpty())
        assertEquals(sea.drops.map { it.x to it.y }, other.drops.map { it.x to it.y })
        assertTrue(sea.heights.contentEquals(other.heights))
    }

    @Test
    fun howeverOftenItIsStruckItKeepsItsWaterInTheGlass() {
        val random = Random(4L)
        repeat(6_000) {
            repeat(random.nextInt(8)) { sea.strike(random.nextFloat() * 2.4f - 1.2f, random.nextFloat() * 3f, random.nextFloat() * .5f) }
            sea.heave(random.nextFloat() * 4f - 1f)
            sea.sway(random.nextFloat() * 4f - 2f)
            sea.step(random.nextFloat() * .12f)
            for (height in sea.heights) assertTrue("frame $it stands at $height", abs(height) <= Sea.HIGHEST + .0001f)
            assertEquals("frame $it holds its volume", 0f, sea.heights.average().toFloat(), .0005f)
            assertTrue(sea.drops.size <= Sea.MOST_DROPS)
            for (drop in sea.drops) assertTrue("a droplet at ${drop.x}, ${drop.y}", abs(drop.x) <= 1f && abs(drop.y) < 1.5f)
        }
        sea.run(5f)
        assertTrue("and it settles after", sea.waves(5f) < .05f)
    }

    @Test
    fun whatIsNoNumberDoesNothing() {
        sea.strike(Float.NaN, 1f, .2f)
        sea.strike(0f, Float.NaN, .2f)
        sea.strike(0f, 1f, Float.NaN)
        sea.heave(Float.NaN)
        sea.sway(Float.NaN)
        sea.step(Float.NaN)
        sea.strike(0f, Float.POSITIVE_INFINITY, 0f)
        sea.run(1f)
        assertTrue(sea.heights.all { it.isFinite() })
    }

    private companion object {
        /** One frame of the tablet's screen, in seconds. */
        const val FRAME = 1f / 60f
    }
}
