package dev.cptdawn.cockpit.stage

import java.io.File
import java.time.Instant
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Standby's sky is the real one: the catalogue is whole, and stars and moon stand where almanacs put them. */
class FirmamentTest {
    private val sky = File("src/main/res/raw/firmament.txt").useLines { Firmament(it) }

    private fun turn(utc: String, offset: Float = 0f) = sky.turn(Instant.parse(utc).toEpochMilli().toDouble(), offset)

    /** The mean of where the lines of the constellation [name] start, or null when one is out of sight behind. */
    private fun middle(name: String): Pair<Float, Float>? {
        val figure = sky.figures.first { it.name == name }
        var x = 0f
        var y = 0f
        for (i in 0 until figure.count) {
            if (!sky.end(figure, i, far = false)) return null
            x += sky.x
            y += sky.y
        }
        return x / figure.count to y / figure.count
    }

    private fun orion() = checkNotNull(middle("ORION")) { "Orion is behind" }

    private fun moonAlong() = checkNotNull(sky.moonAlong) { "the moon is down" }

    @Test
    fun theCatalogueIsWhole() {
        assertTrue("${sky.count} stars", sky.count in 700..1_000)
        assertTrue("${sky.figures.size} figures", sky.figures.size > 40)
        assertTrue("the brightest first", sky.light[0] > .95f && sky.light[sky.count - 1] < .1f)
    }

    @Test
    fun orionStandsInTheSouthOnADecemberMidnightAndIsGoneInJune() {
        turn("2026-12-15T00:00:00Z")
        val (x, y) = orion()
        assertTrue("due south, not at $x", abs(x - 640f) < 90f)
        assertTrue("high over the horizon, not at $y", y < 160f)
        turn("2026-06-15T00:00:00Z")
        val june = middle("ORION")
        assertTrue("under the horizon in June, not at $june", june == null || june.second > 600f)
    }

    @Test
    fun theSkyRisesAtTheLeftAndSetsAtTheRight() {
        turn("2026-12-14T20:00:00Z")
        val evening = orion().first
        turn("2026-12-15T04:00:00Z")
        val morning = orion().first
        assertTrue("from $evening to $morning", evening < 500f && morning > 780f)
    }

    @Test
    fun theZoneTellsTheLongitude() {
        turn("2026-12-15T00:00:00Z")
        val here = orion()
        turn("2026-12-14T18:30:00Z", 5.5f)
        val there = orion()
        assertEquals("midnight looks the same in every zone", here.first, there.first, 6f)
    }

    @Test
    fun theMoonKeepsItsAlmanac() {
        // The total solar eclipse of 12 August 2026, and the full moon of 24 December.
        turn("2026-08-12T17:37:00Z")
        assertTrue("new, not ${sky.phase}", minOf(sky.phase, 1f - sky.phase) < .012f)
        turn("2026-12-24T01:28:00Z")
        assertEquals("full", .5f, sky.phase, .012f)
        turn("2026-12-17T06:00:00Z")
        assertTrue("waxing a week before, not ${sky.phase}", sky.phase in .2f..0.3f)
    }

    @Test
    fun theFullMoonRisesAtSunsetAndStandsHighestAtMidnight() {
        turn("2026-12-24T00:00:00Z")
        assertEquals(.5f, moonAlong(), .05f)
        turn("2026-12-23T19:00:00Z")
        assertTrue("climbing in the evening, at ${sky.moonAlong}", moonAlong() in .02f..0.25f)
        turn("2026-12-24T12:00:00Z")
        assertEquals("down at noon", null, sky.moonAlong)
    }
}
