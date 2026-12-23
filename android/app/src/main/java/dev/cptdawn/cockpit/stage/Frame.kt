package dev.cptdawn.cockpit.stage

import androidx.compose.ui.geometry.Rect
import dev.cptdawn.cockpit.Telemetry
import dev.cptdawn.cockpit.View
import java.util.Random
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin

internal const val WIDE = 1280f
internal const val HIGH = 800f

/** The star's heart: the middle of the windshield. */
internal const val STAR_X = 640f

/** The seam between the open sky and the console's glass. */
internal const val SEAM = 352f

/** How long the full view takes to light up, and how fast its shock front crosses the screen, in pixels a second. */
internal const val IGNITION = 1.5f
internal const val FRONT = 900f

internal const val TAU = (2 * PI).toFloat()

/** The angle on the screen of what stands [turn] turns clockwise from twelve o'clock, in radians. */
internal fun angleAt(turn: Float): Float = turn * TAU - TAU / 4

internal fun eased(t: Float): Float = (1f - t.coerceIn(0f, 1f)).let { 1f - it * it * it }

/**
 * What every part of the picture reads to draw one frame: the time, the stage as Compose last left
 * it, the star's strength and height, and the batches to draw into. The Renderer moves it on once a
 * frame. What it reads of the [telemetry] is read under the Telemetry's lock.
 */
internal class Frame(val telemetry: Telemetry) {
    var set = Stage.Set(-1, emptyList(), View.BLACK, emptyList(), 0, 0, 0f, false)
        private set
    val full: Boolean get() = set.view == View.FULL

    /** The stage's own time in seconds, when the view came up on it, and how long ago that was. */
    var clock = 0.0
        private set
    var shownAt = 0.0
        private set
    var since = 0f
        private set

    /** The frame's own nanoseconds, how many seconds it comes after the last one, and the count of frames so far. */
    var now = 0L
        private set
    var seconds = 0f
        private set
    var count = 0
        private set
    private var last = 0L

    /** The time the frame clock reads, in seconds: what a [Pane.since] is told in. */
    var wall = 0.0
        private set

    /** How far the view has lit up, 0 to 1. */
    var power = 0f
        private set

    /** The star's own strength, eased. */
    var energy = 0f

    /** The star's height on the screen, from where Compose put the eclipse. */
    var starY = 168f

    /** How far down the light comes from that the gas catches: the star, or on Standby the middle of the sky over the planet. */
    val heartY: Float get() = if (full) starY else 420f

    val random = Random(11L)
    val hush = Hush()

    /** What lies behind the worlds, over the ground: stars, streams, the album's aurora. */
    lateinit var behind: Batch
    lateinit var front: Batch
    lateinit var strips: Batch
    lateinit var letters: Batch
    lateinit var atlas: Atlas

    /** How many of the screen's pixels a design pixel is wide. */
    var scale = 1f

    /** Starts a frame at [now], in nanoseconds. */
    fun begin(now: Long) {
        // A long pause (the app in the background) does not fling anything.
        seconds = if (last == 0L) 0f else ((now - last) / 1e9f).coerceIn(0f, .1f)
        last = now
        this.now = now
        wall = now / 1e9
    }

    /** Forgets when the last frame was, so the next one comes no time after it. */
    fun restart() {
        last = 0L
    }

    /** Takes the stage as Compose left it. A new view lights up from now. */
    fun take(next: Stage.Set) {
        if (next.view != set.view) {
            shownAt = clock
            energy = 0f
        }
        set = next
    }

    /** Moves the stage's own time on by the frame's seconds. */
    fun advance() {
        clock += seconds
        count++
        since = (clock - shownAt).toFloat()
        power = eased(((clock - shownAt) / IGNITION).toFloat())
    }

    /** A slow swell from 0 to 1 and back, once in [period] seconds. */
    fun breathe(period: Double): Float = (.5 + .5 * sin(clock / period * 2 * PI)).toFloat()

    /** The Host's time now in epoch milliseconds, or null before it was first heard. */
    fun hostMillis(): Double? {
        val at = telemetry.heardAt ?: return null
        return at.toEpochMilli() + (now - telemetry.heardNanos) / 1e6
    }
}

/**
 * Calls [act] with the index of each cell within [reach] of [word], and how far the cell's middle is
 * from it, on a grid of [wide] by [high] cells, each [cell] design pixels across. Only those cells
 * are measured, as words change while the picture moves.
 */
internal inline fun nearWord(word: Rect, reach: Float, cell: Float, wide: Int, high: Int, act: (index: Int, away: Float) -> Unit) {
    val left = ((word.left - reach) / cell).toInt().coerceIn(0, wide)
    val right = ((word.right + reach) / cell).toInt().coerceIn(-1, wide - 1)
    val top = ((word.top - reach) / cell).toInt().coerceIn(0, high)
    val bottom = ((word.bottom + reach) / cell).toInt().coerceIn(-1, high - 1)
    for (iy in top..bottom) for (ix in left..right) {
        val x = (ix + .5f) * cell
        val y = (iy + .5f) * cell
        act(iy * wide + ix, max(max(max(word.left - x, x - word.right), max(word.top - y, y - word.bottom)), 0f))
    }
}

/** Where the open sky keeps its light down, because words stand there. */
internal class Hush {
    /** How much of the sky's light shows in each [HUSH_CELL] of the windshield and of Standby's sky, in percent. */
    val lightPercent = ByteArray(HUSH_WIDE * HUSH_HIGH)
    var words = emptyList<Rect>()
        private set

    /** Keeps the light off [words] from now on. */
    fun keep(words: List<Rect>) {
        if (words == this.words) return
        this.words = words
        lightPercent.fill(100)
        for (word in words) nearWord(word, HUSH + 5f, HUSH_CELL, HUSH_WIDE, HUSH_HIGH) { i, away ->
            val shows = (((away - 5f) / HUSH).coerceIn(0f, 1f) * 100).toInt()
            if (shows < lightPercent[i]) lightPercent[i] = shows.toByte()
        }
    }

    /** How much of the sky's light shows at ([x], [y]): none where words stand, and all of it a little way off. */
    fun at(x: Float, y: Float): Float =
        lightPercent[(y / HUSH_CELL).toInt().coerceIn(0, HUSH_HIGH - 1) * HUSH_WIDE + (x / HUSH_CELL).toInt().coerceIn(0, HUSH_WIDE - 1)] / 100f

    companion object {
        /** How far from words the sky's light comes back, in design pixels. */
        private const val HUSH = 16f
        const val HUSH_CELL = 5f
        const val HUSH_WIDE = 256
        const val HUSH_HIGH = 120
    }
}
