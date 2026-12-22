package dev.cptdawn.cockpit.stage

import dev.cptdawn.cockpit.Docket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the sky tells: the hour, the bytes in flight, the song, and what has just closed. */
class SkyTest {
    @Test
    fun theSunRisesAtTheLeftCrossesByEveningAndPassesUnderAtNight() {
        assertEquals("it stands on the horizon at sunrise", 0f, sun(6f).height, .01f)
        assertTrue("morning is left of evening", sun(8f).x < sun(17f).x)
        assertTrue("noon is over the horizon", sun(12f).height > 0f)
        assertTrue("midnight is under it", sun(0f).height < -50f)
        assertEquals("full day", 1f, sun(12f).day, 0f)
        assertEquals("deep night", 0f, sun(0.5f).day, 0f)
        assertTrue("the dawn comes before the sun", sun(5.5f).day in .2f..1f)
    }

    @Test
    fun theSunNeverJumps() {
        var last = sun(0f)
        for (minute in 1..24 * 60) {
            val now = sun((minute / 60f) % 24f)
            assertTrue("at minute $minute", Math.abs(now.x - last.x) < 4f && Math.abs(now.height - last.height) < 2f && Math.abs(now.day - last.day) < .05f)
            last = now
        }
    }

    @Test
    fun theFullViewsSkyWarmsOnlyAroundSunriseAndSunset() {
        assertEquals(1f, warmth(6f), 1e-3f)
        assertEquals(1f, warmth(18.5f), 1e-3f)
        assertEquals(0f, warmth(12f), 0f)
        assertEquals(0f, warmth(0f), 0f)
    }

    @Test
    fun aStreamFillsByTheTenfoldAndAnIdleOneIsEmpty() {
        assertEquals(0f, flow(0f), 0f)
        assertEquals(0f, flow(900f), 0f)
        assertEquals(.4f, flow(100_000f), 1e-3f)
        assertEquals(1f, flow(5e9f), 0f)
    }

    @Test
    fun aSongAlwaysGetsTheSameWorldAndAnotherSongAnother() {
        val seed = seedOf("Song A", listOf("Artist One"))
        assertEquals(seed, seedOf("Song A", listOf("Artist One")), 0f)
        assertNotEquals(seed, seedOf("Song B", listOf("Artist One")))
        assertNotEquals(seed, seedOf("Song A", listOf("Artist Two")))
        assertTrue(seed in 0f..1f)
    }

    private fun counts(yours: Int, agents: Int) = Docket.Counts(
        yours = Docket.Yours(triage = 1, build = 1, review = 1, openedToday = 0, closedToday = yours),
        agents = Docket.Agents(waiting = 1, openedToday = 0, closedToday = agents),
        parked = 0,
        repos = emptyList(),
    )

    @Test
    fun onlyWhatClosesWhileItWatchesSendsAShootingStar() {
        val closings = Closings()
        assertEquals("the first counts are the day so far", Closed(0, 0), closings.heard(counts(5, 9)))
        assertEquals(Closed(1, 0), closings.heard(counts(6, 9)))
        assertEquals(Closed(0, 2), closings.heard(counts(6, 11)))
        assertEquals("a gap in the feed closes nothing", Closed(0, 0), closings.heard(null))
        assertEquals(Closed(0, 0), closings.heard(counts(6, 11)))
        assertEquals("a new day starts over", Closed(0, 0), closings.heard(counts(0, 0)))
        assertEquals(Closed(1, 1), closings.heard(counts(1, 1)))
    }
}
