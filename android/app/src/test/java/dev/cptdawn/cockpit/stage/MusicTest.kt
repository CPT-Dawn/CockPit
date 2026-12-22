package dev.cptdawn.cockpit.stage

import dev.cptdawn.cockpit.Pulse
import dev.cptdawn.cockpit.Telemetry
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.round
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the picture takes from the music, and the great wave that a drop sends, frame by frame at sixty a second. */
class MusicTest {
    private val stage = Stage()
    private val frame = Frame(Telemetry())
    private val music = Music(frame, stage)
    private var told = 0
    private val tsunami = Tsunami(frame, music, Sea()) { told++ }
    private var frames = 0L

    private val dye = floatArrayOf(1f, 0f, 0f)

    /** One frame, with the Pulse [pulse] gives on every second. */
    private fun frame(pulse: (Int) -> Pulse?) {
        if (frames % 2 == 0L) pulse((frames / 2).toInt())?.let(stage::hear)
        frame.begin(1_000_000_000L + frames * 16_666_667L)
        frame.advance()
        music.listen()
        frames++
    }

    /** A drum every [every] Pulses over a held chord. */
    private fun drums(every: Int, kick: Float = .9f): (Int) -> Pulse? = { i ->
        val low = max(.1f, 1f - (i % every) * .2f)
        Pulse(floatArrayOf(low, low, .5f, .5f, .5f, .4f, .4f, .4f), if (i % every == 0) kick else 0f)
    }

    @Test
    fun aDrumSendsAFrontThatRunsOutAndIsSpent() {
        music.front(STAR_X, 168f, 40f)
        var last = 0f
        var most = 0f
        repeat(100) {
            frame { null }
            assertTrue("it only runs outward", music.fronts[2] >= last)
            last = music.fronts[2]
            most = max(most, music.fronts[3])
        }
        assertTrue("it bends the sky by $most", most in 15f..40f)
        assertEquals("and is spent", 0f, music.fronts[3], 0f)
    }

    @Test
    fun theStarsRingNeverStrobesHoweverFastTheDrums() {
        var rings = 0
        var before = 99f
        // Ten hits a second for ten seconds.
        repeat(600) {
            frame(drums(every = 3))
            if (music.ringAt < before) rings++
            before = music.ringAt
        }
        assertTrue("$rings rings in 10 s", rings in 5..30)
    }

    @Test
    fun theSkySwingsWithADrumAndComesToRest() {
        repeat(120) { frame(drums(every = 15)) }
        var most = 0f
        repeat(60) {
            frame(drums(every = 15))
            most = max(most, abs(music.thump))
        }
        assertTrue("it swings by $most", most in 3f..40f)
        repeat(180) { frame { null } }
        assertEquals(0f, music.thump, .1f)
    }

    @Test
    fun musicThatStopsWithoutAWordEndsByItself() {
        repeat(180) { frame(drums(every = 15)) }
        assertTrue("it plays: ${music.playing}", music.playing > .9f)
        repeat(360) { frame { null } }
        assertTrue("it has ended: ${music.playing}", music.playing < .02f)
        assertTrue(music.bands.all { it < .01f })
    }

    /** How long the great wave takes from now until it has clashed, in seconds. */
    private fun clash(pulse: (Int) -> Pulse?): Float {
        tsunami.rise(1f, dye, dye, dye)
        var passed = 0
        while (tsunami.runs && passed < 600) {
            frame(pulse)
            tsunami.move()
            passed++
        }
        return passed / 60f
    }

    @Test
    fun theWallsClashOnABeatWhereTheTempoIsSure() {
        // 120 a minute: a drum each half second.
        val song = drums(every = 15)
        repeat(60 * 14) { frame(song) }
        assertTrue("the tempo is sure: ${music.ear.sure}", music.ear.sure > .35f)
        // It rises somewhere inside a beat.
        repeat(11) { frame(song) }
        val lasts = clash(song)
        assertTrue("it took $lasts s", lasts in .7f..2.4f)
        val phase = music.phase
        assertTrue("it clashed at $phase of the beat", abs(phase - round(phase)) < .12f)
        assertTrue("and told the gas so", told > 0)
    }

    @Test
    fun withoutATempoTheWallsStillMeet() {
        val lasts = clash { null }
        assertEquals(1.15f, lasts, .05f)
    }

    @Test
    fun theHatsStayOnTheirSideAndOnTheScreen() {
        for (pan in listOf(-1f, -.5f, 0f, .5f, 1f)) for (chance in listOf(0f, .5f, 1f)) {
            val x = hatsAt(pan, chance)
            assertTrue("a pan of $pan threw them at $x", x in 40f..WIDE - 40f)
        }
        assertTrue("all left stays left", hatsAt(-1f, 1f) < STAR_X)
        assertTrue("all right stays right", hatsAt(1f, 0f) > STAR_X)
    }

    @Test
    fun aRollerComesOnlyNowAndThen() {
        var rolls = 0
        repeat(60 * 20) {
            frame { null }
            val before = told
            tsunami.roll(1f, 1f, dye, dye)
            tsunami.move()
            if (told > before && it > 0 && !rolling) rolls++
            rolling = told > before
        }
        assertTrue("$rolls rollers in 20 s", rolls in 1..3)
    }

    private var rolling = false
}
