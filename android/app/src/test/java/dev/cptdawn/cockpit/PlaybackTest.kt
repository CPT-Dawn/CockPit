package dev.cptdawn.cockpit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The playback bar's model on a test clock: nanoseconds on the tablet's monotonic timeline, as the frame clock gives them. */
class PlaybackTest {
    private val second = 1_000_000_000L

    private fun song(positionMs: Long?, playing: Boolean = true, lengthMs: Long? = 215_000, rate: Double = 1.0, title: String = "Song A") =
        Track(title, listOf("Artist One"), "Album A", playing, positionMs = positionMs, lengthMs = lengthMs, rate = rate)

    @Test
    fun theFillRunsOnAtTheRateWhilePlaying() {
        val playback = Playback()
        playback.heard(song(30_000), nanos = 5 * second)

        assertEquals(30_000.0, playback.positionMs(5 * second), 0.5)
        assertEquals(32_000.0, playback.positionMs(7 * second), 0.5)
        assertEquals(32_000f / 215_000f, playback.fraction(7 * second)!!, 1e-6f)

        playback.heard(song(32_000, rate = 1.5), nanos = 7 * second)
        assertEquals(35_000.0, playback.positionMs(9 * second), 0.5)
    }

    @Test
    fun theFillHoldsWhilePaused() {
        val playback = Playback()
        playback.heard(song(30_000, playing = false), nanos = 0)

        assertEquals(30_000.0, playback.positionMs(0), 0.5)
        assertEquals(30_000.0, playback.positionMs(60 * second), 0.5)
        assertFalse(playback.playing)
    }

    @Test
    fun theFillStopsAtTheEndOfTheTrack() {
        val playback = Playback()
        playback.heard(song(214_000), nanos = 0)

        assertEquals(215_000.0, playback.positionMs(10 * second), 0.5)
        assertEquals(1f, playback.fraction(10 * second)!!, 1e-6f)
    }

    @Test
    fun aSnapshotThatCorrectsDriftMovesTheFillWithoutAJump() {
        val playback = Playback()
        playback.heard(song(30_000), nanos = 0)
        // Two seconds on, the player is 60 ms further than the tablet ran it.
        playback.heard(song(32_060), nanos = 2 * second)

        assertEquals("no jump as it arrives", 32_000.0, playback.positionMs(2 * second), 0.5)
        // Each frame moves the fill on by little more than the time that passed, never at once.
        var last = playback.positionMs(2 * second)
        for (frame in 1..120) {
            val now = 2 * second + frame * second / 60
            val step = playback.positionMs(now) - last
            assertTrue("frame $frame moved $step ms", step in 0.0..30.0)
            last = playback.positionMs(now)
        }
        assertEquals("caught up within a second", 33_060.0, playback.positionMs(3 * second), 1.0)
    }

    @Test
    fun aSeekOfATenthOfASecondMovesTheFillQuicklyToo() {
        val playback = Playback()
        playback.heard(song(30_000, playing = false), nanos = 0)
        playback.heard(song(30_100, playing = false), nanos = 2 * second)

        assertEquals(30_000.0, playback.positionMs(2 * second), 0.5)
        assertEquals(30_100.0, playback.positionMs(2 * second + second / 2), 2.0)
    }

    @Test
    fun aShortSeekMovesTheFillQuicklyToo() {
        val playback = Playback()
        playback.heard(song(30_000), nanos = 0)
        // Two seconds on, the player is 600 ms further: no drift of two clocks goes that far.
        playback.heard(song(32_600), nanos = 2 * second)

        assertEquals(33_100.0, playback.positionMs(2 * second + second / 2), 10.0)
    }

    @Test
    fun aSeekMovesTheFillQuicklyToItsNewPlace() {
        val playback = Playback()
        playback.heard(song(30_000), nanos = 0)
        playback.heard(song(100_000), nanos = 2 * second)

        // It sets off from where it was, rather than jumping in one frame...
        val first = playback.positionMs(2 * second + second / 60)
        assertTrue("one frame on it is at $first", first < 95_000)
        // ...and is there within half a second, not sweeping across over seconds.
        assertEquals(100_500.0, playback.positionMs(2 * second + second / 2), 700.0)
        assertEquals(101_000.0, playback.positionMs(3 * second), 50.0)
    }

    @Test
    fun aNewTrackMovesTheFillQuicklyToItsPlace() {
        val playback = Playback()
        playback.heard(song(200_000), nanos = 0)
        playback.heard(song(0, title = "Song B"), nanos = 2 * second)

        assertTrue(playback.positionMs(2 * second + second / 60) > 10_000)
        assertEquals(1_000.0, playback.positionMs(3 * second), 50.0)
    }

    @Test
    fun aNewTrackWhosePositionComesAfterItMovesTheFillQuicklyFromWhereItWas() {
        val playback = Playback()
        playback.heard(song(200_000), nanos = 0)
        playback.step(1f)
        // The Host sends a new track at once, and its position once the player has said it.
        playback.heard(song(null, title = "Song B"), nanos = 2 * second)
        playback.heard(song(0, title = "Song B"), nanos = 2 * second + second / 20)

        val start = 2 * second + second / 20
        assertTrue(playback.positionMs(start + second / 60) > 10_000)
        assertEquals(1_000.0, playback.positionMs(start + second), 50.0)
        assertTrue(playback.shown)
    }

    /** Asserts the fill sets off from [from] at [start], moves by no more than a tenth of the bar in any frame, and is at [to] a second on. */
    private fun assertFillGlides(playback: Playback, start: Long, from: Float, to: Float) {
        assertEquals("no jump as it arrives", from, playback.fraction(start)!!, 0.01f)
        var last = playback.fraction(start)!!
        for (frame in 1..60) {
            val now = start + frame * second / 60
            val step = playback.fraction(now)!! - last
            assertTrue("frame $frame moved the fill by $step", kotlin.math.abs(step) <= 0.1f)
            last = playback.fraction(now)!!
        }
        assertEquals(to, playback.fraction(start + second)!!, 0.005f)
    }

    @Test
    fun aSameLookingTrackOfAnotherLengthMovesTheFillOnTheFade() {
        val playback = Playback()
        // Paused halfway through a two-minute recording, the player moves to a one-minute one of
        // the same title, artists and album, a third of the way in.
        playback.heard(song(60_000, playing = false, lengthMs = 120_000), nanos = 0)
        playback.heard(song(20_000, playing = false, lengthMs = 60_000), nanos = 2 * second)

        assertFillGlides(playback, start = 2 * second, from = 0.5f, to = 1f / 3)
    }

    @Test
    fun aLookAlikeWhosePositionComesOnceTheBarHasFoldedAwayStillMovesOnTheFade() {
        val playback = Playback()
        playback.heard(song(60_000, playing = false, lengthMs = 120_000), nanos = 0)
        playback.step(1f)
        // The one-minute look-alike comes without a position, and the bar folds away before it has one.
        playback.heard(song(null, playing = false, lengthMs = 60_000), nanos = 2 * second)
        playback.step(1f)
        playback.heard(song(20_000, playing = false, lengthMs = 60_000), nanos = 4 * second)

        assertFillGlides(playback, start = 4 * second, from = 0.5f, to = 1f / 3)
    }

    @Test
    fun aRecordingAfterALiveStreamFillsFromTheStart() {
        val playback = Playback()
        playback.heard(song(5_423_000, playing = false, lengthMs = null, title = "Night Radio"), nanos = 0)
        playback.heard(song(43_000, playing = false), nanos = 2 * second)

        assertFillGlides(playback, start = 2 * second, from = 0f, to = 43_000f / 215_000)
    }

    @Test
    fun aLiveStreamHasNoLengthAndNoFill() {
        val playback = Playback()
        playback.heard(song(5_423_000, lengthMs = null), nanos = 0)

        assertTrue(playback.live)
        assertNull(playback.fraction(second))
        assertEquals(5_424_000.0, playback.positionMs(second), 0.5)
    }

    @Test
    fun theBarUnfoldsForATrackWithAPositionAndFoldsAwayWhenNothingPlays() {
        val playback = Playback()
        playback.heard(song(30_000), nanos = 0)
        assertTrue(playback.shown)
        playback.step(2f)
        assertEquals(1f, playback.unfold.value, 1e-6f)

        playback.heard(null, nanos = 2 * second)
        assertFalse(playback.shown)
        playback.step(0.1f)
        val folding = playback.unfold.value
        assertTrue("it folds, not vanishes: $folding", folding in 0.05f..0.95f)
        playback.step(2f)
        assertEquals(0f, playback.unfold.value, 1e-6f)
    }

    @Test
    fun aPlayerWithoutAPositionShowsNoBar() {
        val playback = Playback()
        playback.heard(song(null), nanos = 0)

        assertFalse(playback.shown)
        playback.step(2f)
        assertEquals(0f, playback.unfold.value, 1e-6f)
    }

    @Test
    fun playTimesReadAsMinutesAndSecondsAndHoursPastOne() {
        assertEquals("0:00", playTime(0.0))
        assertEquals("1:01", playTime(61_999.0))
        assertEquals("3:35", playTime(215_000.0))
        assertEquals("1:30:23", playTime(5_423_000.0))
    }
}
