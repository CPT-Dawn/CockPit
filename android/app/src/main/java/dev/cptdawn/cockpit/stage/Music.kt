package dev.cptdawn.cockpit.stage

import dev.cptdawn.cockpit.Pulse
import kotlin.math.exp
import kotlin.math.min

/** Follows the music the PC plays, for the parts that move with it. */
internal class Music(private val frame: Frame, private val stage: Stage, private val gas: GasEngine) {
    /** The music, eased so it moves the light and never flashes it: each band's loudness, and the last drum's push. */
    val bands = FloatArray(Pulse.BANDS)
    var beat = 0f
        private set

    /** The ring of light the last drum sent out through the corona: how hard it hit, and how far the ring has run, in design pixels. */
    var ring = 0f
        private set
    var ringAt = 0f
        private set
    private var lastPulse: Pulse? = null
    private var pulseAt = 0.0

    /** Follows the music: each band rises at once and sinks slowly, and a drum's push is spent within half a second. */
    fun listen() {
        val seconds = frame.seconds
        // A Link that breaks sends no silence, so a Pulse that is not followed by another ends by itself.
        val latest = stage.pulse
        if (latest !== lastPulse) {
            lastPulse = latest
            pulseAt = frame.clock
        }
        val pulse = latest.takeIf { frame.clock - pulseAt < PULSE_LASTS }
        for (i in bands.indices) {
            val to = pulse?.bands?.get(i) ?: 0f
            bands[i] += (to - bands[i]) * min(1f, seconds * if (to > bands[i]) 16f else 5f)
        }
        beat *= exp(-seconds / .22f)
        ring *= exp(-seconds / .30f)
        ringAt += seconds * RING_SPEED
        val kick = stage.kicked()
        if (pulse == null || kick <= 0f) return
        if (kick > beat) beat += (kick - beat) * .6f
        if (kick > .25f && frame.full) {
            // Under three rings a second, so a roll of drums never makes the star strobe.
            if (ringAt > RING_APART) {
                ring = kick
                ringAt = 0f
            }
            val y = frame.starY
            gas.tell { burst(STAR_X, y, 150f * kick, 190f) }
        }
    }

    private companion object {
        /** How long after its last Pulse the music has stopped, in seconds. */
        const val PULSE_LASTS = .4

        /** How fast a drum's ring runs out through the corona, in design pixels a second. */
        const val RING_SPEED = 210f

        /** How far a ring has run before the next may start. */
        const val RING_APART = 75f
    }
}
