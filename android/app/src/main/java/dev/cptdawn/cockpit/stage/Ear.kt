package dev.cptdawn.cockpit.stage

import dev.cptdawn.cockpit.Pulse
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Hears change in the music's Pulses. The Host's gain keeps a loud song near the top of every band,
 * so loudness alone says little. The Ear measures each band against what it did lately, and tells
 * the drums, the beat and the passages of the song apart. Every value but [tempo] is 0 to 1.
 *
 * It belongs to one thread. [hear] takes each Pulse as it comes, and [rest] the time in which none
 * did. Neither allocates.
 */
internal class Ear {
    /** Each band's loudness against its own range of the last 3 s. A band that hardly moves stays calm. */
    val level = FloatArray(Pulse.BANDS)

    /** How hard each band suddenly rose in this Pulse, once for each rise, and 0 for none. */
    val hit = FloatArray(Pulse.BANDS)

    /** How hard each drum hit in this Pulse, once for each hit, and 0 for none. */
    var kick = 0f
        private set
    var snare = 0f
        private set
    var hat = 0f
        private set

    /** How much harder the last [kick] turned out to be, in the Pulse that says so. The Host may tell one hit twice. */
    var swell = 0f
        private set

    /** How full and dense this part is against the song so far, over 1 to 2 s: low in a breakdown, high in a chorus. */
    val intensity get() = passage.intensity

    /** Rises over 1 to 4 s while the bass is gone from a song that had it. */
    val lull get() = passage.lull

    /** How hard the bass came back after a [lull], in the one Pulse where it did, and 0 otherwise. */
    val drop get() = passage.drop

    /** The tension before a drop: the highs and the hits climb while the bass is thin. */
    val build get() = passage.build

    /** How much the bands of a voice sing: they hold their loudness and stand out, as no drum does. */
    var voice = 0f
        private set

    /** Beats a second, folded into 72 to 156 a minute, and 0 while unknown. */
    val tempo get() = beat.tempo

    /** Where in the beat this Pulse is: 0 on the beat, and nearly 1 just before the next. */
    val phase get() = beat.phase

    /** How far to trust [tempo] and [phase]. */
    val sure get() = beat.sure

    private val ranges = Array(Pulse.BANDS) { BandRange() }
    private val passage = SongPassage()
    private val beat = BeatClock()

    /** What each band rose by in this Pulse, as a share of its range. */
    private val rise = FloatArray(Pulse.BANDS)
    private val sinceHit = IntArray(Pulse.BANDS) { LONG_AGO }
    private var sinceKick = LONG_AGO
    private var sinceSnare = LONG_AGO
    private var sinceHat = LONG_AGO
    private var lastKick = 0f

    /** The hardest rise of the middle bands together of late, which a snare comes near. */
    private var strongest = 0f

    /** How loud the voice's bands have been without a break. */
    private val held = FloatArray(Pulse.BANDS)

    /** How long there has been no sound, and how much of a rest has not been stepped yet, in seconds. */
    private var quiet = 0f
    private var owed = 0f

    /** Takes in one [pulse], [PULSE] after the last. */
    fun hear(pulse: Pulse) {
        owed = 0f
        step(pulse.bands, pulse.kick)
    }

    /** Lets [seconds] pass without a Pulse: everything eases to nothing, and within [FORGETS] the song is forgotten. */
    fun rest(seconds: Float) {
        still()
        owed = min(owed + seconds, FORGETS + PULSE)
        while (owed >= PULSE) {
            owed -= PULSE
            step(SILENCE, 0f)
        }
    }

    /** What [phase] will be in [seconds], if the beat goes on as it does. */
    fun phaseAhead(seconds: Float): Float = beat.ahead(seconds)

    private fun step(bands: FloatArray, struck: Float) {
        still()
        var loud = 0f
        for (band in bands) loud += band / Pulse.BANDS
        if (loud < SILENT) {
            hush()
            return
        }
        quiet = 0f
        var hits = 0
        var onset = 0f
        for (i in bands.indices) {
            val range = ranges[i]
            range.follow(bands[i])
            level[i] = range.level
            rise[i] = range.rise
            onset += ONSET_SHARES[i] * min(1f, range.rise)
            sinceHit[i]++
            if (range.sudden && sinceHit[i] > HIT_REST) {
                sinceHit[i] = 0
                hit[i] = min(1f, range.rise)
                hits++
            }
        }
        strike(struck)
        sing(bands, loud)
        passage.step(bands, loud, hits)
        beat.step(onset + ONSET_KICK * max(kick, swell) + ONSET_SNARE * snare)
    }

    /** One Pulse without sound. The bands' ranges wait for the song to go on, until it is forgotten. */
    private fun hush() {
        if (quiet >= FORGETS) return
        quiet += PULSE
        for (i in level.indices) {
            level[i] *= HUSH_KEEPS
            held[i] = 0f
            ranges[i].silence()
        }
        voice *= HUSH_KEEPS
        passage.hush(quiet)
        beat.step(0f)
        if (quiet >= FORGETS) forget()
    }

    private fun forget() {
        level.fill(0f)
        voice = 0f
        strongest = 0f
        for (range in ranges) range.forget()
        passage.forget()
        beat.forget()
    }

    /** Ends what lasts one Pulse. */
    private fun still() {
        hit.fill(0f)
        kick = 0f
        snare = 0f
        hat = 0f
        swell = 0f
        passage.drop = 0f
    }

    /** Tells the drums apart: the kick is the Host's to hear, and the others show in which bands rise together. */
    private fun strike(struck: Float) {
        sinceKick++
        sinceSnare++
        sinceHat++
        if (struck >= KICK_LEAST) {
            if (sinceKick > KICK_REST) {
                sinceKick = 0
                kick = struck
                lastKick = struck
            } else if (struck > lastKick) {
                swell = struck - lastKick
                lastKick = struck
            }
        }
        var together = 0
        var middle = 0f
        for (i in SNARE_FIRST..SNARE_LAST) {
            if (rise[i] > SNARE_EACH) together++
            middle += rise[i] / (SNARE_LAST - SNARE_FIRST + 1)
        }
        // A kick's click reaches the middle bands too, but not the upper ones.
        val upper = (rise[SNARE_LAST - 1] + rise[SNARE_LAST]) / 2
        val stands = middle > strongest * SNARE_STANDS
        strongest = max(middle, strongest - strongest * PULSE / SNARE_REMEMBERS)
        if (together >= SNARE_TOGETHER && middle > SNARE_LEAST && upper > SNARE_LEAST && stands && sinceSnare > SNARE_REST) {
            sinceSnare = 0
            snare = min(1f, middle)
        }
        // A snare rings at the top as well, for a Pulse or two.
        val top = (rise[Pulse.BANDS - 2] + rise[Pulse.BANDS - 1]) / 2
        if (top > HAT_LEAST && sinceHat > HAT_REST && sinceSnare > HAT_REST) {
            sinceHat = 0
            hat = min(1f, top)
        }
    }

    /** A drum leaves its bands at once and a voice holds them, so only what lasts counts, against the whole sound's loudness. */
    private fun sing(bands: FloatArray, loud: Float) {
        var lasting = 0f
        for (i in VOICE_FIRST..VOICE_LAST) {
            held[i] = min(bands[i], held[i] + (bands[i] - held[i]) * PULSE / VOICE_HOLDS)
            lasting += held[i] / (VOICE_LAST - VOICE_FIRST + 1)
        }
        val sings = ((lasting / loud - VOICE_FROM) / (VOICE_FULL - VOICE_FROM)).coerceIn(0f, 1f)
        voice += (sings - voice) * PULSE / VOICE_EASES
    }

    companion object {
        /** From one Pulse to the next, in seconds. */
        const val PULSE = 1f / 30

        /** How long a silence lasts until the song before it is forgotten, in seconds. */
        const val FORGETS = 5f

        private val SILENCE = FloatArray(Pulse.BANDS)

        /** The bands' mean under which there is no sound. */
        private const val SILENT = .02f

        /** What a Pulse of silence leaves of what is drawn: a tenth after half a second. */
        private const val HUSH_KEEPS = .86f

        /** Longer than any rest between two hits, in Pulses. */
        private const val LONG_AGO = 1000

        /** How many Pulses after a hit the same drum or band is still that hit. The Host tells each kick once and none for 80 ms after it; an older Host may tell one twice, two Pulses apart. */
        private const val HIT_REST = 3
        private const val KICK_REST = 2
        private const val SNARE_REST = 4
        private const val HAT_REST = 2

        /** A softer kick is the bass moving, not a drum. */
        private const val KICK_LEAST = .04f

        /** The bands a snare or a clap lifts together, about 340 Hz to 6 kHz, and how many of them it must. */
        private const val SNARE_FIRST = 3
        private const val SNARE_LAST = 6
        private const val SNARE_TOGETHER = 3

        /** What a snare lifts each of them by, and all of them on average, as a share of their range. */
        private const val SNARE_EACH = .2f
        private const val SNARE_LEAST = .38f

        /** How near a snare comes to the hardest of late, and how long that one is remembered, in seconds. */
        private const val SNARE_STANDS = .75f
        private const val SNARE_REMEMBERS = 5f

        /** What a hat lifts the top two bands by, as a share of their range. */
        private const val HAT_LEAST = .32f

        /** The bands a voice lives in, about 340 Hz to 2.9 kHz. */
        private const val VOICE_FIRST = 3
        private const val VOICE_LAST = 5

        /** How long a band takes to count as held, and the voice to come and go, in seconds. */
        private const val VOICE_HOLDS = .3f
        private const val VOICE_EASES = .3f

        /** How loud what is held must be against the whole sound: from where a voice shows to where it leads. */
        private const val VOICE_FROM = .9f
        private const val VOICE_FULL = 1.25f

        /** How much a rise of each band, a kick and a snare say about where the beat is. The bass wanders off it, and the snare seldom does. */
        private val ONSET_SHARES = floatArrayOf(.25f, .2f, .1f, .12f, .12f, .12f, .1f, .08f)
        private const val ONSET_KICK = .5f
        private const val ONSET_SNARE = .6f
    }
}

/** One band against its own range of the last 3 s. */
private class BandRange {
    private var low = 0f
    private var high = 0f
    private var last = 0f
    private var before = 0f
    private var usual = USUAL_FIRST
    private var fresh = true

    /** Where in its range the band is, spread so that a song fills 0 to 1. */
    var level = 0f
        private set

    /** What it rose by, as a share of its range. An attack that falls between two Pulses rises over both. */
    var rise = 0f
        private set

    /** Whether that rise stands out from the usual ones. */
    var sudden = false
        private set

    fun follow(now: Float) {
        if (fresh) {
            fresh = false
            low = now - LEAST / 2
            high = now + LEAST / 2
        }
        low = min(now, low + (now - low) * Ear.PULSE / REMEMBERS)
        high = max(now, high + (now - high) * Ear.PULSE / REMEMBERS)
        val range = max(LEAST, high - low)
        val place = min(1f, (now - low) / range / CEILING)
        level = place * (BEND + (1 - BEND) * place)
        val step = max(0f, now - last)
        val rose = max(0f, now - min(last, before))
        sudden = rose > usual * SUDDEN_TIMES + SUDDEN_LEAST
        rise = rose / range
        usual += (step - usual) * USUAL_SHARE
        before = last
        last = now
    }

    fun silence() {
        last = 0f
        before = 0f
    }

    fun forget() {
        silence()
        usual = USUAL_FIRST
        fresh = true
    }

    private companion object {
        /** How long the range remembers a peak or a dip, in seconds. */
        const val REMEMBERS = 3f

        /** The narrowest range: a band that moves less is held, and its wiggles stay small. */
        const val LEAST = .2f

        /** The share of the range that already counts as its top, and how much of the middle is kept: a song spends most of its time high in its range. */
        const val CEILING = .97f
        const val BEND = .7f

        /** A sudden rise is this many times the usual one, and this much more. */
        const val SUDDEN_TIMES = 2.2f
        const val SUDDEN_LEAST = .045f

        /** How much each Pulse moves the usual rise, about a second's worth, and what it is before a song. */
        const val USUAL_SHARE = .04f
        const val USUAL_FIRST = .03f
    }
}

/** Follows the song's passages: how full it is, when the bass leaves, and when it comes back. */
private class SongPassage {
    var intensity = 0f
        private set
    var lull = 0f
        private set
    var drop = 0f
    var build = 0f
        private set

    private val fullness = SongExtent(FULL_LOW, FULL_HIGH, FULL_LEAST)
    private val density = SongExtent(0f, DENSE_HIGH, DENSE_LEAST)
    private var full = 0f
    private var dense = 0f

    /** The bass now, falling slowly enough to bridge two kicks, and as the song had it. */
    private var bass = 0f
    private var had = 0f
    private var bassLast = 0f
    private var bassBefore = 0f

    /** How long the bass has been gone, and how long since the last drop, in seconds. */
    private var gone = 0f
    private var sinceDrop = DROP_APART

    /** The highs and the hits, each over about a second and over several. */
    private var highs = 0f
    private var highsLong = 0f
    private var hitsLong = 0f
    private var heard = 0f

    fun step(bands: FloatArray, loud: Float, hits: Int) {
        heard += Ear.PULSE
        sinceDrop += Ear.PULSE
        val low = max(bands[0], bands[1])
        comeBack(low)
        bass = max(low, bass - bass * Ear.PULSE / BASS_FALLS)
        had += (bass - had) * Ear.PULSE / if (bass > had) BASS_LEARNT else BASS_FORGOTTEN
        gone = if (had > BASS_LEAST && bass < had * BASS_GONE) min(LULL_FULL, gone + Ear.PULSE) else max(0f, gone - Ear.PULSE * LULL_ENDS)
        lull = ((gone - LULL_FROM) / (LULL_FULL - LULL_FROM)).coerceIn(0f, 1f)

        // The bass counts once more, as a part without it sounds empty however loud the rest is.
        full += ((loud * 2 + low) / 3 - full) * Ear.PULSE / PART_EASES
        dense += (hits.toFloat() / Pulse.BANDS - dense) * Ear.PULSE / PART_EASES
        val part = FULL_SHARE * fullness.place(full) + (1 - FULL_SHARE) * density.place(dense)
        intensity += (part - intensity) * Ear.PULSE / INTENSITY_EASES

        climb((bands[5] + bands[6] + bands[7]) / 3)
    }

    /** Hears whether the bass is back at once, after it was gone long enough to be missed. */
    private fun comeBack(low: Float) {
        val jump = low - min(bassLast, bassBefore)
        bassBefore = bassLast
        bassLast = low
        if (gone < DROP_AFTER || low < had * DROP_BACK || jump < had * DROP_JUMP || sinceDrop < DROP_APART) return
        drop = (DROP_LEAST + (1 - DROP_LEAST) * lull) * min(1f, low / had)
        sinceDrop = 0f
        gone = 0f
        build = 0f
    }

    private fun climb(high: Float) {
        if (heard <= Ear.PULSE) {
            highs = high
            highsLong = high
        }
        highs += (high - highs) * Ear.PULSE
        highsLong += (high - highsLong) * Ear.PULSE / CLIMB_LASTS
        hitsLong += (dense - hitsLong) * Ear.PULSE / CLIMB_LASTS
        val thin = if (had > BASS_LEAST) (1.4f - bass / had * 1.4f).coerceIn(0f, 1f) else 0f
        val climbing = max(0f, highs - highsLong) / CLIMB_HIGHS + max(0f, dense - hitsLong) / CLIMB_HITS
        build += (thin * min(1f, climbing) - build) * Ear.PULSE / BUILD_EASES
    }

    /** One Pulse without sound, [quiet] seconds into it: no bass is missed in it, but a song may hold its breath before a drop. */
    fun hush(quiet: Float) {
        sinceDrop += Ear.PULSE
        if (quiet > BREATH) {
            lull *= FADES
            gone *= FADES
        }
        intensity *= FADES
        build *= FADES
        full *= FADES
        dense *= FADES
        bassLast = 0f
        bassBefore = 0f
    }

    fun forget() {
        intensity = 0f
        lull = 0f
        build = 0f
        full = 0f
        dense = 0f
        bass = 0f
        had = 0f
        gone = 0f
        highs = 0f
        highsLong = 0f
        hitsLong = 0f
        heard = 0f
        sinceDrop = DROP_APART
        fullness.forget()
        density.forget()
    }

    private companion object {
        /** What the fullness and the density of a song reach before it has shown its own, and the least they span. */
        const val FULL_LOW = .3f
        const val FULL_HIGH = .6f
        const val FULL_LEAST = .25f
        const val DENSE_HIGH = .06f
        const val DENSE_LEAST = .05f

        /** How much of the intensity is fullness. The rest is density. */
        const val FULL_SHARE = .7f

        /** How long the parts and the intensity take to follow, in seconds. */
        const val PART_EASES = .8f
        const val INTENSITY_EASES = .6f

        /** How fast the bass falls between two kicks, and how long the song's own takes to be learnt and forgotten, in seconds. */
        const val BASS_FALLS = .7f
        const val BASS_LEARNT = 2f
        const val BASS_FORGOTTEN = 40f

        /** A song with less bass than this has none to miss, and a bass under this share of its own is gone. */
        const val BASS_LEAST = .2f
        const val BASS_GONE = .5f

        /** How long the bass is gone when the lull begins and when it is full, in seconds, and how much faster it ends. */
        const val LULL_FROM = .5f
        const val LULL_FULL = 4f
        const val LULL_ENDS = 8f

        /** How long the bass must be gone before its return is a drop, and how far apart two drops are, in seconds. */
        const val DROP_AFTER = 1.8f
        const val DROP_APART = 8f

        /** How much of the song's bass must be back, and how suddenly, for a drop, and how hard the least one is. */
        const val DROP_BACK = .7f
        const val DROP_JUMP = .3f
        const val DROP_LEAST = .35f

        /** What a build is measured against: the last seconds, and by how much the highs and the hits outgrow them. */
        const val CLIMB_LASTS = 6f
        const val CLIMB_HIGHS = .14f
        const val CLIMB_HITS = .06f
        const val BUILD_EASES = .7f

        /** The longest silence that is still part of the song, in seconds. */
        const val BREATH = 1f

        /** What a Pulse of silence leaves of a passage: a tenth after a second. */
        const val FADES = .926f
    }
}

/** The lowest and highest a slow value has been in the song, from a first guess that wears off over a minute. */
private class SongExtent(private val firstLow: Float, private val firstHigh: Float, private val least: Float) {
    private var low = firstLow
    private var high = firstHigh

    /** Where [now] is between the two, 0 to 1. */
    fun place(now: Float): Float {
        low += (now - low) * Ear.PULSE / if (now < low) REACHES else REMEMBERS
        high += (now - high) * Ear.PULSE / if (now > high) REACHES else REMEMBERS
        return (1 - (high - now) / max(least, high - low)).coerceIn(0f, 1f)
    }

    fun forget() {
        low = firstLow
        high = firstHigh
    }

    private companion object {
        /** How long a new extreme takes to count, and an old one to wear off, in seconds. */
        const val REACHES = 1f
        const val REMEMBERS = 45f
    }
}

/**
 * Finds the beat in the onsets and keeps time with it. The onsets of the last seconds are laid over
 * themselves at every lag up to [LAGS] Pulses, and the tempo is the one whose half beat and first
 * four beats match best. The search takes a few tempos each Pulse, so no Pulse costs much. A clock runs at that
 * tempo, and leans gently towards where the onsets fall, so its phase never jumps.
 */
private class BeatClock {
    /** Beats a second, or 0 while unknown. */
    val tempo get() = if (known) speed else 0f
    val phase get() = if (known) turn else 0f
    var sure = 0f
        private set

    private var known = false
    private var speed = 0f
    private var turn = 0f

    /** The last onsets against their mean, in a ring, and the place of the next. */
    private val past = FloatArray(RING)
    private var at = 0
    private var mean = 0f
    private var heard = 0

    /** How well the onsets match themselves at each lag, and at none. */
    private val match = FloatArray(LAGS + 1)
    private var power = 0f

    /** The tempos on trial, how well each fits, and which is next. */
    private val fits = FloatArray(TRIALS)
    private var trial = 0
    private var rival = 0
    private var rivalWins = 0
    private var fit = 0f

    /**
     * Where on the clock's face the onsets fall: a sum of arrows for the beat, one for its halves and
     * one for its quarters, and how long the arrows would be if they all pointed one way.
     */
    private val east = FloatArray(HANDS)
    private val north = FloatArray(HANDS)
    private var weight = 0f

    /** How well the onsets fall on the clock's beat, and how far it still has to turn to a better place, in turns. */
    private var gathered = 0f
    private var toTurn = 0f
    private var strays = 0

    fun ahead(seconds: Float): Float = if (known) (turn + speed * seconds).let { it - floor(it) } else 0f

    fun step(onset: Float) {
        heard++
        mean += (onset - mean) * Ear.PULSE / MEAN_LASTS
        val x = onset - mean
        power = power * MATCH_KEEPS + x * x
        for (lag in 1..LAGS) match[lag] = match[lag] * MATCH_KEEPS + x * past[(at - lag) and (RING - 1)]
        past[at] = x
        at = (at + 1) and (RING - 1)
        repeat(TRIALS_A_PULSE) {
            fits[trial] = fitOf(PERIODS[trial]) * LIKELY[trial]
            if (++trial == TRIALS) {
                trial = 0
                choose()
                if (speed > 0f) look()
            }
        }
        if (speed > 0f) keepTime(x)
        trust()
    }

    /**
     * How well the onsets match themselves half a beat of [period] Pulses back and one to four beats
     * back, 1 at best. The half and the bar of four tell a beat from the three against four that
     * plays across it.
     */
    private fun fitOf(period: Float): Float {
        if (power < POWER_LEAST) return 0f
        var sum = 0f
        for (i in BEATS.indices) {
            val lag = period * BEATS[i]
            val below = lag.toInt()
            val part = lag - below
            sum += (match[below] * (1 - part) + match[below + 1] * part) * BEAT_SHARES[i]
        }
        return max(0f, sum / power)
    }

    /** Ends a round of trials: the clock's own tempo is brought up to date, or gives way to a better one that stays better. */
    private fun choose() {
        var best = 0
        for (i in 1 until TRIALS) if (fits[i] > fits[best]) best = i
        val found = FASTEST / STEP.pow(best + peak(best))
        fit = fits[best]
        if (heard < HEARS_FIRST || fits[best] <= FIT_FROM) {
            rivalWins = 0
            return
        }
        if (speed > 0f && abs(found / speed - 1) < SAME) {
            speed += (found - speed) * FOLLOWS
            rivalWins = 0
            return
        }
        val own = if (speed > 0f) fitOf(1 / (speed * Ear.PULSE)) else 0f
        if (fits[best] < own * RIVAL_BETTER) {
            rivalWins = 0
            return
        }
        rivalWins = if (abs(best - rival) <= 2) rivalWins + 1 else 1
        rival = best
        if (speed == 0f || rivalWins >= RIVAL_WINS) take(found)
    }

    /** How far the top of the curve through the fits lies from its highest trial, in trials. */
    private fun peak(best: Int): Float {
        if (best == 0 || best == TRIALS - 1) return 0f
        val bend = fits[best - 1] - 2 * fits[best] + fits[best + 1]
        return if (bend < 0f) ((fits[best - 1] - fits[best + 1]) / (2 * bend)).coerceIn(-.5f, .5f) else 0f
    }

    /** Runs the clock at [found] beats a second from now on, and reads from the last onsets where they fall on it. */
    private fun take(found: Float) {
        speed = found
        rivalWins = 0
        east.fill(0f)
        north.fill(0f)
        weight = 0f
        toTurn = 0f
        strays = 0
        for (back in min(RING, heard) - 1 downTo 0) point(past[(at - 1 - back) and (RING - 1)], turn - speed * Ear.PULSE * (back + 1))
        // Until now nobody has seen the clock, so it may start on the beat.
        if (!known) lean(-place(gathering(0, PLACES)))
    }

    private fun keepTime(x: Float) {
        turn += speed * Ear.PULSE
        point(x, turn)
        val near = gathering(PLACES - NEAR, 2 * NEAR + 1)
        gathered = pull(near)
        val most = LEAN_MOST * speed * Ear.PULSE
        if (toTurn == 0f) {
            lean((-place(near) * Ear.PULSE / LEANS).coerceIn(-most, most))
        } else {
            val turns = toTurn.coerceIn(-most, most)
            lean(turns)
            toTurn -= turns
        }
    }

    /** Looks round the whole face for a better place for the beat, and turns to it when it stays better. */
    private fun look() {
        if (toTurn != 0f) return
        val best = gathering(0, PLACES)
        strays = if (pull(best) > gathered * STRAY_BETTER) strays + 1 else 0
        if (strays < STRAY_WINS) return
        strays = 0
        toTurn = -place(best)
    }

    /** The place on the face, of [count] from [first], where the onsets gather most. */
    private fun gathering(first: Int, count: Int): Int {
        var best = first
        var most = Float.NEGATIVE_INFINITY
        for (i in first until first + count) {
            val pulls = pull(i)
            if (pulls > most) {
                most = pulls
                best = i
            }
        }
        return best and (PLACES - 1)
    }

    /** How much the onsets gather at a [place] of the face, the beat counting most and its quarters least. */
    private fun pull(place: Int): Float {
        var sum = 0f
        var angle = place
        for (hand in 0 until HANDS) {
            val i = angle and (PLACES - 1)
            sum += HAND_SHARES[hand] * (east[hand] * COSINES[i] + north[hand] * COSINES[(i - PLACES / 4) and (PLACES - 1)])
            angle *= 2
        }
        return sum
    }

    /** How far [place] is from the beat, from half a turn before it to half a turn after. */
    private fun place(place: Int): Float = (if (place > PLACES / 2) place - PLACES else place) / PLACES.toFloat()

    /** Adds an onset at [turn] on the clock's face. */
    private fun point(x: Float, turn: Float) {
        var c = cos(turn * TURN)
        var s = sin(turn * TURN)
        for (hand in 0 until HANDS) {
            east[hand] = east[hand] * ARROWS_KEEP + x * c
            north[hand] = north[hand] * ARROWS_KEEP + x * s
            // The next hand turns twice as fast.
            val twice = 2 * s * c
            c = c * c - s * s
            s = twice
        }
        weight = weight * ARROWS_KEEP + abs(x)
    }

    /** Moves the clock by [turns], and the arrows with it. */
    private fun lean(turns: Float) {
        turn += turns
        turn -= floor(turn)
        var c = cos(turns * TURN)
        var s = sin(turns * TURN)
        for (hand in 0 until HANDS) {
            val e = east[hand] * c - north[hand] * s
            north[hand] = east[hand] * s + north[hand] * c
            east[hand] = e
            val twice = 2 * s * c
            c = c * c - s * s
            s = twice
        }
    }

    private fun trust() {
        val together = if (weight > 0f) max(0f, gathered) / weight else 0f
        val trusted = ((fit - FIT_FROM) / (FIT_FULL - FIT_FROM)).coerceIn(0f, 1f) * min(1f, together / TOGETHER_FULL)
        sure += ((if (speed > 0f) trusted else 0f) - sure) * Ear.PULSE / TRUST_EASES
        if (sure > KNOWN_FROM) known = true
        if (sure < KNOWN_UNTIL && known) {
            known = false
            speed = 0f
        }
    }

    fun forget() {
        known = false
        speed = 0f
        turn = 0f
        sure = 0f
        past.fill(0f)
        match.fill(0f)
        fits.fill(0f)
        mean = 0f
        power = 0f
        heard = 0
        trial = 0
        rivalWins = 0
        fit = 0f
        east.fill(0f)
        north.fill(0f)
        weight = 0f
        gathered = 0f
        toTurn = 0f
        strays = 0
    }

    private companion object {
        /** A whole turn of the clock, in radians. */
        const val TURN = (2 * PI).toFloat()

        /** The fastest tempo on trial, in beats a second, how many there are, and how much slower each is than the last. */
        const val FASTEST = 2.6f
        const val TRIALS = 64
        val STEP = (2.6f / 1.2f).pow(1f / (TRIALS - 1))
        val PERIODS = FloatArray(TRIALS) { STEP.pow(it) / (FASTEST * Ear.PULSE) }

        /** How likely each tempo is before a song is heard: a song fits its half and its double too, and most are near 120 a minute. */
        val LIKELY = FloatArray(TRIALS) {
            val octaves = ln(FASTEST / STEP.pow(it) / 2f) / ln(2f)
            exp(-.5f * octaves * octaves)
        }

        /** How many are tried each Pulse: all of them in a quarter of a second. */
        const val TRIALS_A_PULSE = 8

        /** How many beats back the onsets must match, how much each says, and the longest lag that takes, in Pulses. */
        val BEATS = floatArrayOf(.5f, 1f, 2f, 3f, 4f)
        val BEAT_SHARES = floatArrayOf(.2f, .2f, .2f, .1f, .3f)
        const val LAGS = 101

        /** How many onsets are kept, a power of two over [LAGS]. */
        const val RING = 128

        /** What a Pulse leaves of the matches, for a memory of 6 s, and of the arrows, for one of 5 s. */
        val MATCH_KEEPS = exp(-Ear.PULSE / 6f)
        val ARROWS_KEEP = exp(-Ear.PULSE / 5f)

        /** How long the onsets' mean remembers, in seconds. */
        const val MEAN_LASTS = 1.5f

        /** Onsets with less power than this are nothing to find a beat in. */
        const val POWER_LEAST = .05f

        /** How many Pulses are heard before a first guess. */
        const val HEARS_FIRST = 90

        /** The fit from which there is a beat at all, and that of a sure one. */
        const val FIT_FROM = .08f
        const val FIT_FULL = .32f

        /** The clock's hands turn once, twice and four times a beat. How much each says about where the beat is. */
        const val HANDS = 3
        val HAND_SHARES = floatArrayOf(1f, .6f, .5f)

        /** The places on the face, a power of two, their cosines, and how many of them either side of the beat are near it. */
        const val PLACES = 64
        val COSINES = FloatArray(PLACES) { cos(it * TURN / PLACES) }
        const val NEAR = 6

        /** How much better another place must gather the onsets, and for how many rounds on end, for the clock to turn to it. */
        const val STRAY_BETTER = 1.3f
        const val STRAY_WINS = 12

        /** How much of the onsets must fall in one place for the phase to be sure. */
        const val TOGETHER_FULL = .4f

        /** A tempo this near the clock's is the same one, and how much of the difference each round takes. */
        const val SAME = .04f
        const val FOLLOWS = .2f

        /** How much better another tempo must fit, and for how many rounds on end, to be taken instead. */
        const val RIVAL_BETTER = 1.15f
        const val RIVAL_WINS = 8

        /** How long the clock takes to lean onto the beat, in seconds, and by what share of its speed it may at most. */
        const val LEANS = .8f
        const val LEAN_MOST = .2f

        /** How long trust takes to come and go, in seconds, and where a tempo becomes known and unknown. */
        const val TRUST_EASES = .8f
        const val KNOWN_FROM = .15f
        const val KNOWN_UNTIL = .05f
    }
}
