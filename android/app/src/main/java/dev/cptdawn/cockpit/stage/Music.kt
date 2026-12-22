package dev.cptdawn.cockpit.stage

import dev.cptdawn.cockpit.Pulse
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Follows the music the PC plays, for the parts that move with it: what its [ear] made of the Pulses
 * since the last frame, eased so it moves the picture and never flashes it.
 */
internal class Music(private val frame: Frame, private val stage: Stage) {
    val ear = Ear()

    /** Each band against its own recent range: up at once, down slowly. And where it lies between the speakers, -1 all left to 1 all right. */
    val bands = FloatArray(Pulse.BANDS)
    val pan = FloatArray(Pulse.BANDS)

    /** Whether music plays, 0 to 1, and how full this part of the song is; both change over a second or so. */
    var playing = 0f
        private set
    var intensity = 0f
        private set

    /** What was hit since the last frame, 0 for nothing: the bass drum, the snare, the hats, and the bass coming back after a lull. */
    var kick = 0f
        private set
    var snare = 0f
        private set
    var hat = 0f
        private set
    var drop = 0f
        private set

    /** The last bass drum's push, spent within half a second, and how far the sky stands thrown outward by it, as a speaker's cone does: it swings back past rest. */
    var beat = 0f
        private set
    var thump = 0f
        private set
    private var thumpSpeed = 0f

    /** How far the sky has drawn its breath for the beat about to fall, 0 to 1. */
    var breath = 0f
        private set

    /** How hard the ship surges ahead: at once on a drop, a little on each drum, and gone within a second or two. */
    var surge = 0f
        private set

    /** The ring of light the last drum sent out through the corona: how hard it hit, and how far the ring has run, in design pixels. */
    var ring = 0f
        private set
    var ringAt = 0f
        private set

    /** The fronts that run through the sky and bend it, four floats each: where from, how far out, and how far they shift it, in design pixels. */
    val fronts = FloatArray(MOST_FRONTS * 4)
    private val frontAge = FloatArray(MOST_FRONTS) { 9f }
    private val frontHard = FloatArray(MOST_FRONTS)
    private var nextFront = 0

    private var quietFor = 9f

    /** When the last Pulse was heard. */
    private var heardAt = 0.0

    /** How far through the beat the song is now, 0 to 1, moved on from the last Pulse. */
    val phase: Float get() = ear.phaseAhead((frame.clock - heardAt).toFloat().coerceIn(0f, .1f))

    fun listen() {
        val seconds = frame.seconds
        kick = 0f
        snare = 0f
        hat = 0f
        drop = 0f
        quietFor += seconds
        while (true) {
            val pulse = stage.pulse() ?: break
            // Every Pulse is heard, also where two came between two frames: each hit is in only one.
            ear.hear(pulse)
            if (pulse.bands.any { it > 0f }) quietFor = 0f
            heardAt = frame.clock
            // A hit the Host reports again, harder, only adds what it grew by.
            kick = max(kick, max(ear.kick, ear.swell * .5f))
            snare = max(snare, ear.snare)
            hat = max(hat, ear.hat)
            drop = max(drop, ear.drop)
            for (i in pan.indices) pan[i] += (pulse.pan[i] - pan[i]) * .25f
        }
        // A Link that breaks sends no silence, so the music ends by itself.
        val plays = quietFor < PULSE_LASTS
        if (!plays) ear.rest(seconds)
        playing += ((if (plays) 1f else 0f) - playing) * min(1f, seconds * if (plays) 2.5f else 1.1f)
        intensity += (ear.intensity * playing - intensity) * min(1f, seconds * 2f)
        for (i in bands.indices) {
            val to = if (plays) ear.level[i] else 0f
            bands[i] += (to - bands[i]) * min(1f, seconds * if (to > bands[i]) 30f else 7f)
        }
        swing(seconds)
    }

    /** Moves what the drums set going. */
    private fun swing(seconds: Float) {
        beat = max(beat * exp(-seconds / .20f), kick)
        thumpSpeed += kick * THUMP + drop * THUMP
        thumpSpeed -= (thump * THUMP_STIFF + thumpSpeed * THUMP_DRAG) * seconds
        thump += thumpSpeed * seconds
        surge = max(surge * exp(-seconds / .9f), max(drop, kick * .22f * (.4f + intensity)))
        // The breath is drawn over the last third before a beat, and only where the tempo is sure.
        val near = ((phase - .62f) / .38f).coerceIn(0f, 1f)
        breath = near * near * ear.sure * playing
        ring *= exp(-seconds / .30f)
        ringAt += seconds * RING_SPEED
        // Under three rings a second, so a roll of drums never makes the star strobe.
        if (kick > .25f && ringAt > RING_APART) {
            ring = kick
            ringAt = 0f
        }
        for (i in 0 until MOST_FRONTS) {
            frontAge[i] += seconds
            val t = frontAge[i]
            // It leaves fast and slows, and has spent itself in a second.
            fronts[i * 4 + 2] = FRONT_FROM + FRONT_REACH * (1f - exp(-t * 1.9f))
            fronts[i * 4 + 3] = if (t > 1.6f) 0f else frontHard[i] * exp(-t * 2.4f) * min(1f, t * 14f)
        }
    }

    /** Sends a front out from ([x], [y]) that shifts the sky by [hard] design pixels as it passes. */
    fun front(x: Float, y: Float, hard: Float) {
        val i = nextFront
        nextFront = (nextFront + 1) % MOST_FRONTS
        fronts[i * 4] = x
        fronts[i * 4 + 1] = y
        frontAge[i] = 0f
        frontHard[i] = hard
    }

    companion object {
        /** As many fronts as the blend shader holds. */
        const val MOST_FRONTS = 3

        /** How long after its last Pulse the music has stopped, in seconds. */
        private const val PULSE_LASTS = .4f

        /** How fast a drum's ring runs out through the corona, in design pixels a second, and how far it has run before the next may start. */
        private const val RING_SPEED = 210f
        private const val RING_APART = 75f

        /** Where a front sets out and how much further it gets, in design pixels. */
        private const val FRONT_FROM = 60f
        private const val FRONT_REACH = 820f

        /** The cone's kick, in design pixels a second, the spring that pulls it home and what slows it. */
        private const val THUMP = 520f
        private const val THUMP_STIFF = 420f
        private const val THUMP_DRAG = 15f
    }
}
