package dev.cptdawn.cockpit

import java.util.Locale
import kotlin.math.exp

/**
 * Where the playing track has got to, as the playback bar draws it. Each Snapshot's position is
 * true at the Snapshot's time; between Snapshots it runs on at the track's rate while playing on
 * the tablet's monotonic clock (the frame clock's nanoseconds), and holds while paused.
 *
 * Each Snapshot that finds the bar off its track's position moves it there quickly, over a few
 * tenths of a second, from where it is: never in one frame. A seek or a new track, however short
 * the move, goes there as fast as a drift of the two clocks is corrected; that drift, read again at
 * every beat, is tens of milliseconds, less than a pixel of the bar, so its correction never
 * shows. A new track's bar moves from where the old one was, even when its position came a
 * Snapshot after it, or after the bar folded away: from the same place along the bar, or from its
 * start after a live stream, whose bar has no fill. A recording of another length is a new track,
 * however alike it looks. Fed on the UI thread as Snapshots arrive; drawing reads it.
 */
class Playback {
    /** How far the bar is unfolded: 1 while a track has a position, folding to 0 when none has. */
    val unfold = Glide(initial = 0f)

    /** A track with a position is playing or paused: the bar shows. */
    var shown = false
        private set

    var playing = false
        private set

    /** The track's length; null for a live stream. Kept while the bar folds away. */
    var lengthMs: Long? = null
        private set

    /** A live stream: a position but no length. */
    val live: Boolean get() = lengthMs == null

    /** The last track that had a position: the one the bar shows, or showed as it folds. */
    private var track: Track? = null

    /** The track's own position at [anchorNanos], and the rate it runs on at while playing. */
    private var anchorMs = 0.0
    private var anchorNanos = 0L
    private var rate = 1.0

    /** How far the bar was off the track's position at [offsetNanos], fading over [SETTLE_SECONDS]. */
    private var offsetMs = 0.0
    private var offsetNanos = 0L

    /** Takes a Snapshot's [track], which arrived at [nanos]. */
    fun heard(track: Track?, nanos: Long) {
        val position = track?.positionMs
        if (track == null || position == null) {
            // The bar folds away showing where it was.
            if (shown) anchorAt(nanos)
            shown = false
            playing = false
            unfold.aim(0f, over = FOLD_SECONDS)
            return
        }
        val was = this.track
        // The bar moves on from where it last was, even once it has folded away.
        val before = if (was != null) shownMs(nanos) else null
        val wasLength = lengthMs
        anchorMs = position.toDouble()
        anchorNanos = nanos
        rate = track.rate
        playing = track.playing
        lengthMs = track.lengthMs
        val now = anchorMs.coerceIn(0.0, lengthMs?.toDouble() ?: Double.MAX_VALUE)
        // A recording that looks the same but runs another length is another track.
        val sameTrack = was != null && was.title == track.title && was.artists == track.artists && was.album == track.album &&
            was.lengthMs == track.lengthMs
        offsetNanos = nanos
        offsetMs = when {
            before == null -> 0.0
            sameTrack -> before - now
            // From the same place along the bar, whatever the new track's length; from its start
            // after a live stream, whose bar has no fill.
            else -> {
                val length = track.lengthMs
                when {
                    length == null -> before - now
                    wasLength == null -> -now
                    else -> before / wasLength * length - now
                }
            }
        }
        this.track = track
        shown = true
        unfold.aim(1f, over = FOLD_SECONDS)
    }

    /** Where the track is at [nanos], in ms, by the Snapshots alone. */
    private fun trackMs(nanos: Long): Double {
        val ran = if (playing) (nanos - anchorNanos).coerceAtLeast(0L) / 1e6 * rate else 0.0
        return (anchorMs + ran).coerceIn(0.0, lengthMs?.toDouble() ?: Double.MAX_VALUE)
    }

    /** Where the bar is at [nanos], in ms: the track's position, with what is left of a correction. */
    private fun shownMs(nanos: Long): Double {
        val since = (nanos - offsetNanos).coerceAtLeast(0L) / 1e9
        val left = offsetMs * exp(-since / SETTLE_SECONDS)
        return (trackMs(nanos) + left).coerceIn(0.0, lengthMs?.toDouble() ?: Double.MAX_VALUE)
    }

    /** Holds the bar where it is at [nanos], as the track goes. */
    private fun anchorAt(nanos: Long) {
        anchorMs = shownMs(nanos)
        anchorNanos = nanos
        offsetMs = 0.0
        playing = false
    }

    /** Where the bar is at [nanos], in ms; 0 before any track had a position. */
    fun positionMs(nanos: Long): Double = shownMs(nanos)

    /** How much of the track the bar fills at [nanos], 0 to 1; null for a live stream. */
    fun fraction(nanos: Long): Float? {
        val length = lengthMs ?: return null
        return (shownMs(nanos) / length).toFloat().coerceIn(0f, 1f)
    }

    /** Moves the fold on by [seconds] of frame time. */
    fun step(seconds: Float) = unfold.step(seconds)

    private companion object {
        /** How quickly a correction fades: to a twentieth in 0.3 s. */
        const val SETTLE_SECONDS = 0.1

        const val FOLD_SECONDS = 0.45f
    }
}

/** A play time as m:ss, or h:mm:ss from an hour on. */
fun playTime(ms: Double): String {
    val total = (ms / 1000).toLong().coerceAtLeast(0)
    val (h, m, s) = Triple(total / 3600, total / 60 % 60, total % 60)
    return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s) else String.format(Locale.ROOT, "%d:%02d", m, s)
}

/**
 * What is left of a recording [lengthMs] long at [ms], as "−2:34" with a true minus sign: the
 * length's whole seconds less the elapsed ones, so the two times the bar shows add up to it.
 */
fun timeLeft(ms: Double, lengthMs: Long): String {
    val left = (lengthMs / 1000 - (ms / 1000).toLong().coerceAtLeast(0)).coerceAtLeast(0)
    return "\u2212" + playTime(left * 1000.0)
}

/** The room [time] takes as it counts: each digit a 0, and never less than two digits of minutes. */
fun timeSlot(time: String): String {
    val slot = time.map { if (it.isDigit()) '0' else it }.joinToString("")
    return if (slot.length < 5) "00:00" else slot
}
