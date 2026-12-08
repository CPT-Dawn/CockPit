package dev.cptdawn.cockpit

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * The soft glow behind the sound deck, in the playing track's album colours (the Host sends two or
 * three with the track). It fades in over [FADE_SECONDS] while the track plays and its spots drift
 * slowly; paused, it fades to a dim glow and holds still; with no colours it fades out. A new track's
 * colours blend in over the same span from whatever shows, so nothing ever jumps or flashes; a track
 * sent before the Host has read its colours keeps the last ones, lit, until its own arrive. Across
 * the deck it reaches fully over the track and only thinly over the Controls, so the switches' red
 * LIVE always reads ([reach]). Fed on the UI thread as Snapshots arrive and stepped by the frame
 * clock; drawing reads [spots].
 */
class AlbumGlow {
    /** One soft spot of colour: its opaque [color], its centre and radius as fractions of the deck's width and height, and how strongly it shows. */
    data class Spot(val color: Int, val x: Float, val y: Float, val radius: Float, val alpha: Float)

    /** How lit the glow is: 1 while playing, [PAUSED] while paused, 0 without colours. */
    private val strength = Glide(initial = 0f)

    /** The colours blended from and to, and how far the blend has run, in seconds. */
    private var from: List<Int> = emptyList()
    private var to: List<Int> = emptyList()
    private var blended = FADE_SECONDS

    /** How far the drift has run, in seconds of play. */
    private var drift = 0.0

    /** Takes a Snapshot's [track]. */
    fun heard(track: Track?) {
        val colours = track?.colours.orEmpty()
        // A track whose colours the Host has yet to read keeps the glow in the last ones, lit as
        // they were, until its own arrive: no dip between songs.
        val waiting = track != null && colours.isEmpty() && to.isNotEmpty() && strength.target != 0f
        val target = when {
            colours.isEmpty() && !waiting -> 0f
            track!!.playing -> 1f
            else -> PAUSED
        }
        if (target != strength.target) strength.aim(target, over = FADE_SECONDS)
        // Without colours the glow fades out, or holds, in the last ones it had.
        if (colours.isEmpty() || colours == to) return
        if (to.isEmpty() || strength.value == 0f) {
            // Nothing shows: the new colours fade in as they are.
            from = colours
            blended = FADE_SECONDS
        } else {
            from = List(SPOTS) { colourOf(it) }
            blended = 0f
        }
        to = colours
    }

    /** Moves the glow on by [seconds] of frame time. */
    fun step(seconds: Float) {
        strength.step(seconds)
        blended = min(FADE_SECONDS, blended + seconds)
        // It drifts at the pace of play: still once paused, so a pause never jerks it.
        val pace = ((strength.value - PAUSED) / (1f - PAUSED)).coerceIn(0f, 1f)
        drift += seconds * pace
        if (strength.value == 0f && strength.target == 0f) {
            from = emptyList()
            to = emptyList()
        }
    }

    /** The glow as it shows now; none without colours. */
    fun spots(): List<Spot> {
        if (to.isEmpty()) return emptyList()
        val alpha = strength.value * GLOW_ALPHA
        return List(SPOTS) { i ->
            val (x, y) = HOMES[i]
            val period = PERIODS[i]
            val turn = 2 * PI * drift / period
            Spot(
                color = colourOf(i),
                x = x + (DRIFT_X * sin(turn + i)).toFloat(),
                y = y + (DRIFT_Y * cos(turn * 0.7 + i * 2)).toFloat(),
                radius = RADII[i],
                alpha = alpha,
            )
        }
    }

    /** Spot [i]'s colour now, part way through any blend. */
    private fun colourOf(i: Int): Int {
        val a = from[i % from.size]
        val b = to[i % to.size]
        val u = blended / FADE_SECONDS
        val mix = u * u * (3 - 2 * u)
        fun channel(shift: Int): Int {
            val ca = (a shr shift) and 0xFF
            val cb = (b shr shift) and 0xFF
            return (ca + (cb - ca) * mix).toInt().coerceIn(0, 255)
        }
        return (0xFF shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }

    companion object {
        /** How long the glow takes to fade in, out or to a pause, and to blend to new colours. */
        const val FADE_SECONDS = 1.5f

        /** How lit the glow stays while the track is paused. */
        const val PAUSED = 0.3f

        /** The glow's strongest alpha, where it reaches fully. */
        const val GLOW_ALPHA = 0.32f

        /** Where the track area gives way to the Controls, as a fraction of the deck's width, and where the glow has thinned out by. */
        private const val CONTROLS_FROM = 0.4f
        private const val THINNED_BY = 0.5f

        /** How much of the glow shows over the Controls, the switches among them. */
        private const val UNDER_CONTROLS = 0.2f

        /**
         * How much of the glow shows at [x], a fraction of the deck's width: all of it over the
         * track, thinning across the divider to [UNDER_CONTROLS] over the Controls.
         */
        fun reach(x: Float): Float {
            val u = ((x - CONTROLS_FROM) / (THINNED_BY - CONTROLS_FROM)).coerceIn(0f, 1f)
            val ease = u * u * (3 - 2 * u)
            return 1f - (1f - UNDER_CONTROLS) * ease
        }

        private const val SPOTS = 3
        private val HOMES = listOf(0.12f to 0.45f, 0.32f to 0.6f, 0.22f to 0.3f)
        private val RADII = listOf(0.34f, 0.3f, 0.26f)

        /** The drift's periods, in seconds of play, and how far it carries each spot. */
        private val PERIODS = listOf(23.0, 31.0, 37.0)
        private const val DRIFT_X = 0.1
        private const val DRIFT_Y = 0.25
    }
}
