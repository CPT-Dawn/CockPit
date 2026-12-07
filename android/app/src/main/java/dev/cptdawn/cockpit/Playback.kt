package dev.cptdawn.cockpit

import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp

/**
 * Where the playing track has got to, as the playback bar draws it. Each Snapshot's position is
 * true at the Snapshot's time; between Snapshots it runs on at the track's rate while playing on
 * the tablet's monotonic clock (the frame clock's nanoseconds), and holds while paused.
 *
 * A Snapshot that finds the bar a little off (the two clocks drift) eases it back onto the track's
 * position over a second or so, never jumping. One more than [SEEK_MS] off, or a new track, is a
 * seek: the bar moves there quickly, from where it was even when the new track's position came a
 * Snapshot after it. Fed on the UI thread as Snapshots arrive; drawing reads it.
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

    /** How far the bar was off the track's position at [offsetNanos], fading over [settle] seconds. */
    private var offsetMs = 0.0
    private var offsetNanos = 0L
    private var settle = DRIFT_SECONDS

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
        // A bar not yet folded away moves on from where it is.
        val before = if (shown || unfold.value > 0f) shownMs(nanos) else null
        val wasLength = lengthMs
        anchorMs = position.toDouble()
        anchorNanos = nanos
        rate = track.rate
        playing = track.playing
        lengthMs = track.lengthMs
        val now = anchorMs.coerceIn(0.0, lengthMs?.toDouble() ?: Double.MAX_VALUE)
        val sameTrack = was != null && was.title == track.title && was.artists == track.artists && was.album == track.album
        offsetNanos = nanos
        when {
            before == null -> {
                offsetMs = 0.0
            }
            !sameTrack -> {
                // From the same place along the bar, whatever the new track's length.
                val along = wasLength?.let { old -> lengthMs?.let { before / old * it } } ?: before
                offsetMs = along - now
                settle = SEEK_SECONDS
            }
            abs(before - now) > SEEK_MS -> {
                offsetMs = before - now
                settle = SEEK_SECONDS
            }
            else -> {
                offsetMs = before - now
                settle = DRIFT_SECONDS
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
        val left = offsetMs * exp(-since / settle)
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
        /** A correction this large is a seek: the two clocks drift far less between Snapshots. */
        const val SEEK_MS = 250.0

        /** How long a drift correction takes to fade, and a seek's quick move. */
        const val DRIFT_SECONDS = 1.0
        const val SEEK_SECONDS = 0.1

        const val FOLD_SECONDS = 0.45f
    }
}

/** A play time as m:ss, or h:mm:ss from an hour on. */
fun playTime(ms: Double): String {
    val total = (ms / 1000).toLong().coerceAtLeast(0)
    val (h, m, s) = Triple(total / 3600, total / 60 % 60, total % 60)
    return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s) else String.format(Locale.ROOT, "%d:%02d", m, s)
}
