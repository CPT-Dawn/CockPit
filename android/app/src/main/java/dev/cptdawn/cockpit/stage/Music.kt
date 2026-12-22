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
    private var heard: Pulse? = null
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
        if (pulse != null && pulse !== heard) {
            heard = pulse
            if (pulse.kick > beat) beat += (pulse.kick - beat) * .6f
            if (pulse.kick > .25f && frame.full) {
                val hard = pulse.kick
                val y = frame.starY
                gas.tell { burst(STAR_X, y, 150f * hard, 190f) }
            }
        }
    }

    private companion object {
        /** How long after its last Pulse the music has stopped, in seconds. */
        const val PULSE_LASTS = .4
    }
}
