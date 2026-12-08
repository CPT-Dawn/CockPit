package dev.cptdawn.cockpit

import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The sound deck's album-colour glow: what the app takes from a Snapshot, and how the glow moves. */
class AlbumGlowTest {
    private val contract = File(System.getProperty("cockpit.contract") ?: "../../contract")

    private fun readings(json: String) = Screen.LinkLost.after(LinkEvent.Line(json)) as Screen.Readings

    private val full = File(contract, "examples/v1/full.json").readText()

    private val song = Track("Song A", listOf("Artist One"), "Album A", playing = true, colours = listOf(0xFFE0A030.toInt(), 0xFF2A3F8C.toInt()))
    private val other = Track("Song B", listOf("Artist One"), "Album A", playing = true, colours = listOf(0xFF10C040.toInt(), 0xFFC04870.toInt(), 0xFF202020.toInt()))

    @Test
    fun aSnapshotsTrackBringsItsColours() {
        assertEquals(listOf(0xFFE0A030.toInt(), 0xFF2A3F8C.toInt(), 0xFFC04870.toInt()), readings(full).track!!.colours)
    }

    @Test
    fun coloursTheAppCannotReadAreNone() {
        for (bad in listOf("""["#e0a030"]""", """["#e0a030", "blue"]""", """["#e0a030", 7]""", """"#e0a030"""", """["#e0a030", "#2a3f8c", "#c04870", "#ffffff"]""")) {
            val json = full.replace(Regex(""""colours": \[[^\]]*\]"""), """"colours": $bad""")
            assertTrue(json != full)
            assertEquals(bad, emptyList<Int>(), readings(json).track!!.colours)
        }
    }

    /** Steps [glow] at 60 frames a second for [seconds], returning each frame's look. */
    private fun frames(glow: AlbumGlow, seconds: Float): List<List<AlbumGlow.Spot>> =
        List((seconds * 60).toInt()) { glow.step(1 / 60f); glow.spots() }

    @Test
    fun withoutColoursThereIsNoGlow() {
        val glow = AlbumGlow()
        glow.heard(song.copy(colours = emptyList()))
        assertTrue(frames(glow, 3f).all { it.isEmpty() })
        glow.heard(null)
        assertTrue(frames(glow, 3f).all { it.isEmpty() })
    }

    @Test
    fun itGlowsInTheTracksColoursAndFadesInRatherThanSnappingOn() {
        val glow = AlbumGlow()
        glow.heard(song)
        val first = frames(glow, 0.1f).last()
        val settled = frames(glow, 3f).last()
        assertTrue("barely lit after 0.1 s: ${first.map { it.alpha }}", first.all { it.alpha < 0.3f * settled.maxOf { s -> s.alpha } })
        assertEquals(song.colours.toSet(), settled.map { it.color }.toSet())
    }

    @Test
    fun itDriftsWhilePlayingAndHoldsWhilePaused() {
        val glow = AlbumGlow()
        glow.heard(song)
        val before = frames(glow, 3f).last()
        val drifted = frames(glow, 5f).last()
        assertTrue("drifts while playing", before.zip(drifted).any { (a, b) -> abs(a.x - b.x) + abs(a.y - b.y) > 0.02f })

        glow.heard(song.copy(playing = false))
        val paused = frames(glow, 3f).last()
        val later = frames(glow, 5f).last()
        assertEquals(paused.map { it.x to it.y }, later.map { it.x to it.y })
        // Paused, it fades to a dim glow: there still, but far fainter.
        val playing = drifted.maxOf { it.alpha }
        assertTrue(later.all { it.alpha > 0f && it.alpha < 0.5f * playing })
    }

    @Test
    fun itNeverStrobesHoweverTheTrackChanges() {
        val glow = AlbumGlow()
        // Play, pause and play again within a blink, change tracks, lose the colours and the track.
        val script = listOf(0.0f to song, 2.0f to song.copy(playing = false), 2.2f to song, 2.3f to song.copy(playing = false), 2.4f to song,
            3.0f to other, 3.1f to song, 4.0f to other.copy(colours = emptyList()), 5.0f to other, 6.0f to null, 6.1f to song)
        var t = 0f
        var last = glow.spots()
        var next = 0
        while (t < 9f) {
            while (next < script.size && script[next].first <= t) glow.heard(script[next++].second)
            glow.step(1 / 60f)
            t += 1 / 60f
            val now = glow.spots()
            for (i in 0 until maxOf(now.size, last.size)) {
                val a = last.getOrNull(i)
                val b = now.getOrNull(i)
                val step = abs((b?.alpha ?: 0f) - (a?.alpha ?: 0f))
                assertTrue("alpha moved $step in one frame at $t s", step < 0.02f)
                if (a != null && b != null) {
                    val channels = listOf(16, 8, 0).maxOf { shift -> abs(((a.color shr shift) and 0xFF) - ((b.color shr shift) and 0xFF)) }
                    assertTrue("colour moved $channels in one frame at $t s", channels <= 6)
                    assertTrue("moved in one frame at $t s", abs(a.x - b.x) < 0.01f && abs(a.y - b.y) < 0.01f)
                }
            }
            last = now
        }
    }

    @Test
    fun aNewTrackKeepsTheLastColoursUntilItsOwnArriveWithNoDipBetween() {
        val glow = AlbumGlow()
        glow.heard(song)
        val lit = frames(glow, 3f).last()
        val full = lit.maxOf { it.alpha }
        // The Host sends the next track before it has read its colours.
        glow.heard(other.copy(colours = emptyList()))
        val waiting = frames(glow, 2f)
        assertTrue("the glow holds while the colours are read", waiting.all { f -> f.size == lit.size && f.all { it.alpha >= full * 0.99f } })
        assertEquals(song.colours.toSet(), waiting.last().map { it.color }.toSet())
        // Then they arrive and the glow fades to them, still lit throughout.
        glow.heard(other)
        val blending = frames(glow, 3f)
        assertTrue("no dip while blending", blending.all { f -> f.all { it.alpha >= full * 0.99f } })
        assertEquals(other.colours.toSet(), blending.last().map { it.color }.toSet())
    }

    @Test
    fun itThinsOutBehindTheSwitchesSoTheirLiveGlowReads() {
        val glow = AlbumGlow()
        glow.heard(song)
        frames(glow, 3f)
        val track = AlbumGlow.reach(0.2f)
        // The Controls' side of the deck, from the divider to its right edge.
        for (x in listOf(0.5f, 0.6f, 0.75f, 0.9f, 1f)) {
            val under = AlbumGlow.reach(x)
            assertTrue("at $x the glow reaches $under", under <= 0.3f * track)
            assertTrue("at $x: ${glow.spots().maxOf { it.alpha } * under}", glow.spots().maxOf { it.alpha } * under <= 0.08f)
        }
    }
}
