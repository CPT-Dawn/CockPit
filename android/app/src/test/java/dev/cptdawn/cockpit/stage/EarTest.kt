package dev.cptdawn.cockpit.stage

import dev.cptdawn.cockpit.Pulse
import java.util.Random
import kotlin.math.abs
import kotlin.math.exp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the Ear hears in made-up songs, played to it Pulse by Pulse. */
class EarTest {
    /** What the Ear said after one Pulse. */
    private class Heard(ear: Ear) {
        val level = ear.level.copyOf()
        val hit = ear.hit.copyOf()
        val kick = ear.kick
        val swell = ear.swell
        val snare = ear.snare
        val hat = ear.hat
        val intensity = ear.intensity
        val lull = ear.lull
        val drop = ear.drop
        val build = ear.build
        val tempo = ear.tempo
        val phase = ear.phase
        val sure = ear.sure
        val voice = ear.voice
    }

    /**
     * A made-up song. Each band has a bed it never falls under, and every drum lifts its own bands
     * and dies away, as in the Host's Pulses. [gain] turns all of it down.
     */
    private class Song(private val gain: Float = 1f, seed: Long = 7) {
        private val noise = Random(seed)
        private val ring = FloatArray(Pulse.BANDS)
        val bed = floatArrayOf(.1f, .15f, .3f, .35f, .35f, .3f, .3f, .3f)
        private var kick = 0f
        private var echo = 0f
        private var echoIn = 0

        /** A drum in the bass, which the Host may report once more, harder, two Pulses on. */
        fun kick(hard: Float = .6f, again: Float = 0f) {
            lift(.95f, 0..1)
            lift(.55f, 2..2)
            kick = hard
            echo = again
            echoIn = 2
        }

        fun snare() = lift(.85f, 2..7)

        fun hat() = lift(.75f, 6..7)

        fun lift(to: Float, bands: IntRange) {
            for (i in bands) ring[i] = maxOf(ring[i], to)
        }

        /** The Pulse of this moment. The drums that ring in it die away before the next. */
        fun next(): Pulse {
            val bands = FloatArray(Pulse.BANDS) { ((maxOf(ring[it], bed[it]) + noise.nextFloat() * .04f) * gain).coerceIn(0f, 1f) }
            for (i in ring.indices) ring[i] *= exp(-PULSE / if (i < 2) .25f else .12f)
            var hard = kick
            if (echo > 0f && echoIn-- == 0) {
                hard = echo
                echo = 0f
            }
            kick = 0f
            return Pulse(bands, hard)
        }
    }

    /** Plays [seconds] of [song] to [ear]. [score] strikes its drums at each step of a quarter beat. */
    private fun play(ear: Ear, song: Song, seconds: Float, beats: Float, score: Song.(step: Int) -> Unit): List<Heard> {
        val heard = ArrayList<Heard>()
        var step = 0
        for (n in 0 until (seconds / PULSE).toInt()) {
            if (n * PULSE * beats * 4 >= step - .001f) song.score(step++)
            ear.hear(song.next())
            heard += Heard(ear)
        }
        return heard
    }

    private val fourOnTheFloor: Song.(Int) -> Unit = { step ->
        if (step % 4 == 0) kick()
        if (step % 8 == 4) snare()
        if (step % 4 == 2) hat()
    }

    /** How far [phase] is from the beat, in beats, whichever side of it. */
    private fun off(phase: Float) = minOf(phase, 1f - phase)

    private fun List<Heard>.after(seconds: Float) = drop((seconds / PULSE).toInt())

    private fun at(name: String, least: Float, value: Float, most: Float) = assertTrue("$name is $value, not from $least to $most", value in least..most)

    @Test
    fun aSteadyBeatIsFoundAndItsPhaseSitsOnTheKick() {
        for (bpm in listOf(100f, 120f, 128f)) {
            val heard = play(Ear(), Song(), 16f, bpm / 60f, fourOnTheFloor).after(8f)
            assertTrue("$bpm: tempo ${heard.minOf { it.tempo } * 60} to ${heard.maxOf { it.tempo } * 60}", heard.all { abs(it.tempo * 60 - bpm) < bpm * .015f })
            assertTrue("$bpm: sure ${heard.minOf { it.sure }}", heard.all { it.sure > .6f })
            val worst = heard.filter { it.kick > 0f }.maxOf { off(it.phase) }
            assertTrue("$bpm: a kick $worst of a beat off", worst < .1f)
        }
    }

    @Test
    fun aHalfTimeBeatUnderSyncopatedBassKeepsItsTempo() {
        val heard = play(Ear(), Song(), 24f, 140f / 60f) { step ->
            val bar = step % 32
            if (bar == 0 || bar == 6 || bar == 20 || bar == 27) kick(.8f)
            if (bar == 8 || bar == 24) snare()
            if (step % 2 == 0) hat()
        }.after(12f)
        assertTrue("tempo ${heard.minOf { it.tempo } * 60} to ${heard.maxOf { it.tempo } * 60}", heard.all { abs(it.tempo * 60 - 140f) < 3f })
        val snares = heard.filter { it.snare > 0f }
        at("snares in 12 s", 6f, snares.size.toFloat(), 8f)
        assertTrue("a snare ${snares.maxOf { off(it.phase) }} of a beat off", snares.all { off(it.phase) < .15f })
    }

    @Test
    fun threesPlayedAcrossTheBeatAreNotTheBeat() {
        val across = setOf(0, 3, 6, 10, 13)
        val heard = play(Ear(), Song(), 24f, 94f / 60f) { step ->
            if (step % 16 in across) kick()
            if (step % 8 == 4) snare()
            if (step % 2 == 0) hat()
        }.after(12f)
        assertTrue("tempo ${heard.minOf { it.tempo } * 60} to ${heard.maxOf { it.tempo } * 60}", heard.all { abs(it.tempo * 60 - 94f) < 2f })
        val snares = heard.filter { it.snare > 0f }
        assertTrue("a snare ${snares.maxOf { off(it.phase) }} of a beat off", snares.all { off(it.phase) < .15f })
    }

    @Test
    fun thePhaseMovesEvenlyAndNeverJumpsNotEvenIntoAnotherSong() {
        val ear = Ear()
        val heard = play(ear, Song(), 14f, 2f, fourOnTheFloor) + play(ear, Song(seed = 8), 16f, 1.6f, fourOnTheFloor)
        val known = heard.dropWhile { it.tempo == 0f }
        at("the first tempo comes after", 0f, (heard.size - known.size) * PULSE, 6f)
        known.zipWithNext { a, b ->
            val step = (b.phase - a.phase + 1f) % 1f
            assertTrue("a step of $step at ${b.tempo} beats a second", step > 0f && step < b.tempo * PULSE * 1.5f)
        }
        at("the new song's tempo", 1.57f, heard.last().tempo, 1.63f)
    }

    @Test
    fun aLookAheadReachesTheBeatWhenThePhaseDoes() {
        val ear = Ear()
        play(ear, Song(), 12f, 2f, fourOnTheFloor)
        val left = (1f - ear.phase) / ear.tempo
        at("the phase at the beat", 0f, off(ear.phaseAhead(left)), .001f)
        assertEquals(ear.phase, ear.phaseAhead(0f), .0001f)
    }

    @Test
    fun aKickToldTwiceIsHeardOnceAndTheRestIsASwell() {
        val heard = play(Ear(), Song(), 10f, 2f) { if (it % 4 == 0) kick(.4f, again = .9f) }
        assertEquals(20, heard.count { it.kick > 0f })
        assertTrue(heard.filter { it.kick > 0f }.all { it.kick == .4f })
        assertEquals(20, heard.count { it.swell > 0f })
        assertEquals(.5f, heard.first { it.swell > 0f }.swell, .001f)
    }

    @Test
    fun everyKickOfAFastRollIsHeard() {
        val ear = Ear()
        val song = Song()
        var heard = 0
        // Three Pulses apart, ten a second, each as hard as the last.
        repeat(90) {
            if (it % 3 == 0) song.kick()
            ear.hear(song.next())
            if (ear.kick > 0f) heard++
        }
        assertEquals(30, heard)
    }

    @Test
    fun everyDrumIsToldApart() {
        val kicks = play(Ear(), Song(), 12f, 2f) { if (it % 4 == 0) kick() }.after(2f)
        assertEquals("a kick is no snare", 0, kicks.count { it.snare > 0f })
        assertEquals("a kick is no hat", 0, kicks.count { it.hat > 0f })
        val hats = play(Ear(), Song(), 12f, 2f) { if (it % 2 == 0) hat() }.after(2f)
        assertEquals("a hat is no snare", 0, hats.count { it.snare > 0f })
        assertEquals(40f, hats.count { it.hat > 0f }.toFloat(), 1f)
        val snares = play(Ear(), Song(), 12f, 2f) { if (it % 8 == 4) snare() }.after(2f)
        assertEquals(10f, snares.count { it.snare > 0f }.toFloat(), 1f)
        assertEquals("a snare's own top is no hat", 0, snares.count { it.hat > 0f })
    }

    @Test
    fun eachRiseOfABandIsOneHit() {
        val heard = play(Ear(), Song(), 12f, 2f) { if (it % 4 == 0) lift(.8f, 4..4) }.after(2f)
        assertEquals(20f, heard.count { it.hit[4] > 0f }.toFloat(), 1f)
        assertTrue(heard.filter { it.hit[4] > 0f }.all { it.hit[4] > .5f })
        assertEquals("a band that stays has none", 0, heard.count { it.hit[2] > 0f })
    }

    @Test
    fun aLoudFlatMasterStillFillsTheLevels() {
        val noise = Random(3)
        val ear = Ear()
        // Every band wanders between .6 and .85, as a loud master does: about once a second.
        val at = FloatArray(Pulse.BANDS) { .7f }
        val levels = List(900) {
            for (i in at.indices) at[i] = (at[i] + (noise.nextFloat() - .5f) * .14f).coerceIn(.6f, .85f)
            ear.hear(Pulse(at.copyOf(), 0f))
            ear.level.copyOf()
        }.drop(150)
        for (band in 0 until Pulse.BANDS) {
            val sorted = levels.map { it[band] }.sorted()
            at("p10 of band $band", 0f, sorted[sorted.size / 10], .25f)
            at("p50 of band $band", .25f, sorted[sorted.size / 2], .7f)
            at("p90 of band $band", .7f, sorted[sorted.size * 9 / 10], 1f)
        }
    }

    @Test
    fun aHeldDroneStaysCalm() {
        val noise = Random(5)
        val ear = Ear()
        val heard = List(600) {
            ear.hear(Pulse(FloatArray(Pulse.BANDS) { .6f + noise.nextFloat() * .03f }, 0f))
            Heard(ear)
        }.drop(150)
        for (band in 0 until Pulse.BANDS) {
            val span = heard.maxOf { it.level[band] } - heard.minOf { it.level[band] }
            assertTrue("band $band swings $span", span < .25f)
        }
        assertEquals(0, heard.count { it.snare > 0f || it.hat > 0f || it.hit.any { hit -> hit > 0f } })
        assertEquals("no beat in it", 0f, heard.last().tempo, 0f)
    }

    @Test
    fun aQuietSongIsHeardLikeALoudOne() {
        val quiet = play(Ear(), Song(gain = .35f), 16f, 2f, fourOnTheFloor).after(8f)
        assertTrue(quiet.all { abs(it.tempo - 2f) < .03f })
        assertEquals(8f, quiet.count { it.snare > 0f }.toFloat(), 1f)
        assertTrue("the bass still fills its level", quiet.maxOf { it.level[0] } > .8f)
    }

    @Test
    fun aBreakdownIsALullAndTheBassComesBackAsOneDrop() {
        val ear = Ear()
        val song = Song()
        val beat = play(ear, song, 20f, 2f, fourOnTheFloor)
        assertEquals("a steady beat drops nothing", 0, beat.count { it.drop > 0f })
        assertTrue("a steady beat has no lull", beat.all { it.lull < .1f })
        assertTrue("nor a build", beat.after(4f).all { it.build < .3f })
        val breakdown = play(ear, song, 8f, 2f) { if (it % 8 == 0) lift(.5f, 3..4) }
        assertEquals(0, breakdown.count { it.drop > 0f })
        at("the lull after 1 s", 0f, breakdown[30].lull, .3f)
        at("the lull after 5 s", .9f, breakdown[150].lull, 1f)
        val chorus = play(ear, song, 12f, 2f, fourOnTheFloor)
        assertEquals("one drop, in the first Pulse", listOf(0), chorus.indices.filter { chorus[it].drop > 0f })
        at("the drop", .7f, chorus[0].drop, 1f)
        at("the lull soon after", 0f, chorus[30].lull, .1f)
        val low = breakdown.last().intensity
        val high = chorus.last().intensity
        assertTrue("the breakdown's $low against the chorus's $high", low < .35f && high > .6f)
    }

    @Test
    fun aHeldBreathBeforeTheDropDoesNotSpoilIt() {
        val ear = Ear()
        val song = Song()
        play(ear, song, 16f, 2f, fourOnTheFloor)
        play(ear, song, 6f, 2f) { if (it % 8 == 0) lift(.5f, 3..4) }
        repeat(21) { ear.hear(Pulse(FloatArray(Pulse.BANDS), 0f)) }
        assertTrue("the lull ${ear.lull} holds through the breath", ear.lull > .9f)
        val chorus = play(ear, song, 4f, 2f, fourOnTheFloor)
        assertEquals(listOf(0), chorus.indices.filter { chorus[it].drop > 0f })
        at("the drop", .7f, chorus[0].drop, 1f)
    }

    @Test
    fun dropsStayRareWhateverTheBassDoes() {
        val ear = Ear()
        val song = Song()
        play(ear, song, 12f, 2f, fourOnTheFloor)
        val heard = play(ear, song, 60f, 2f) { if (it / 4 % 8 == 0) kick() }
        val drops = heard.indices.filter { heard[it].drop > 0f }
        assertTrue("some come", drops.isNotEmpty())
        drops.zipWithNext { a, b -> assertTrue("${(b - a) * PULSE} s apart", (b - a) * PULSE >= 8f) }
    }

    @Test
    fun aRiserUnderThinBassBuilds() {
        val ear = Ear()
        val song = Song()
        play(ear, song, 16f, 2f, fourOnTheFloor)
        val bed = song.bed.copyOf()
        val riser = play(ear, song, 8f, 2f) { step ->
            for (i in 4..7) song.bed[i] = bed[i] + step / 64f * .4f
            if (step % (if (step < 32) 4 else if (step < 48) 2 else 1) == 0) lift(.95f, 3..7)
        }
        at("the build at the top", .6f, riser.last().build, 1f)
        bed.copyInto(song.bed)
        val chorus = play(ear, song, 4f, 2f, fourOnTheFloor)
        at("the build 2 s into the chorus", 0f, chorus[60].build, .15f)
    }

    @Test
    fun aHeldVoiceSingsAndDrumsDoNot() {
        val drums = play(Ear(), Song(), 12f, 2f, fourOnTheFloor)
        val song = Song()
        val sung = play(Ear(), song, 12f, 2f) { step ->
            fourOnTheFloor(step)
            // Words of a beat and a half, a breath after each.
            for (i in 3..5) song.bed[i] = if (step % 8 < 6) .75f else .35f
        }
        val plain = drums.after(4f).map { it.voice }.average()
        val voice = sung.after(4f).map { it.voice }.average()
        assertTrue("sung $voice against drums $plain", voice > .55f && plain < .25f)
    }

    @Test
    fun aPauseEasesToNothingAndIsNoLull() {
        val ear = Ear()
        val song = Song()
        play(ear, song, 14f, 2f, fourOnTheFloor)
        repeat(60) {
            ear.rest(1f / 60)
            assertEquals("no drum in a rest", 0f, ear.kick + ear.snare + ear.hat + ear.swell + ear.drop + ear.hit.sum(), 0f)
        }
        assertTrue("levels ease away in a second", ear.level.all { it < .05f })
        repeat(60) { ear.rest(1f / 60) }
        assertEquals("the pause is no lull", 0f, ear.lull, .05f)
        assertEquals("and its end no drop", 0, play(ear, song, 4f, 2f, fourOnTheFloor).count { it.drop > 0f })
        repeat(360) { ear.rest(1f / 60) }
        assertForgotten(ear)
    }

    @Test
    fun aSilentPulseIsARestToo() {
        val ear = Ear()
        play(ear, Song(), 14f, 2f, fourOnTheFloor)
        repeat(180) { ear.hear(Pulse(FloatArray(Pulse.BANDS), 0f)) }
        assertForgotten(ear)
    }

    @Test
    fun aSingleClickIsOneKickAndNoBeat() {
        val ear = Ear()
        val song = Song()
        song.bed.fill(0f)
        val heard = play(ear, song, 6f, 2f) { if (it == 8) { kick(1f); snare() } }
        assertEquals(1, heard.count { it.kick > 0f })
        assertTrue(heard.all { it.tempo == 0f && it.sure == 0f && it.drop == 0f })
    }

    private fun assertForgotten(ear: Ear) {
        val left = ear.level.sum() + ear.intensity + ear.lull + ear.build + ear.voice + ear.tempo + ear.sure
        assertEquals("nothing is left", 0f, left, .02f)
    }

    private companion object {
        /** From one Pulse to the next, in seconds. */
        const val PULSE = 1f / 30
    }
}
