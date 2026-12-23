package dev.cptdawn.cockpit.stage

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Whose gas fills the sky, and what colour it comes out in. */
class VentsTest {
    @Test
    fun theBusiestGivesMostOfTheGas() {
        val parts = shares(floatArrayOf(.2f, .8f, .4f, 0f, 0f))
        assertEquals("all of the sky is shared out", 1f, parts.sum(), .001f)
        assertEquals("twice as busy gives four times as much", 4f, parts[1] / parts[2], .001f)
        assertTrue("the busiest has more than all the others", parts[1] > .7f)
        assertEquals("the idle give none", 0f, parts[3], 0f)
    }

    @Test
    fun theSameLightIsTheSameGasFromEveryVent() {
        for (vent in Vent.entries) assertEquals("$vent", 400f, vent.each(1f) * vent.places * vent.reach * vent.reach * vent.lingers, .01f)
    }

    @Test
    fun aProcessorIsAsWarmAsItsLoadWhereNoTemperatureIsRead() {
        assertEquals(1f, warmth(1f, null, hot = 90f), 0f)
        assertEquals("cool and idle", 0f, warmth(0f, 30f, hot = 90f), 0f)
        assertTrue("a hot one is warm at half its load", warmth(.5f, 90f, hot = 90f) > .7f)
    }

    @Test
    fun aPcAtRestSharesOutNothing() = assertArrayEquals(FloatArray(5), shares(FloatArray(5)), 0f)

    @Test
    fun gasComesOutInItsOwnColourGoldWhenWarmAndCoralWhenHot() {
        assertEquals(VIOLET, warmed(VIOLET, .2f))
        val warm = warmed(VIOLET, .68f)
        assertTrue("gold", warm.red > .95f && warm.green > .6f && warm.blue < .3f)
        val hot = warmed(VIOLET, 1f)
        assertTrue("coral", hot.red > .95f && hot.green < .35f && hot.blue < .3f)
        assertEquals("nothing is hotter", hot, warmed(MINT, 3f))
    }

    @Test
    fun theColourNeverJumpsAsItWarms() {
        for (own in listOf(MINT, CYAN, VIOLET)) for (i in 0 until 100) {
            val a = warmed(own, i / 100f)
            val b = warmed(own, (i + 1) / 100f)
            assertTrue("at $i %", maxOf(Math.abs(a.red - b.red), Math.abs(a.green - b.green), Math.abs(a.blue - b.blue)) < .04f)
        }
    }
}
