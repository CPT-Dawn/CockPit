package dev.cptdawn.cockpit.stage

import dev.cptdawn.cockpit.History
import kotlin.math.max

/** The shortest line a chart draws a series as, in design pixels: less would read as a stray tick. */
private const val SHORTEST = 4f

/**
 * One series up to the sample before its newest, as points a chart draws: [x] in pixels, 0 at that
 * sample and negative into the past, and its [value], NaN for a gap. The newest sample is the live
 * head's to draw: the line grows from here as the head glides in, rather than jumping to the new
 * value. A point stands for each [pitch] pixels of time, the bucket's peak, so a spike survives and
 * the line holds still as it scrolls; the last point is its sample exactly, where the head came to rest.
 */
class Trace(private val width: Float, private val windowSeconds: Float, private val pitch: Float = 1.5f) {
    var x = FloatArray(256)
        private set
    var value = FloatArray(256)
        private set

    /** How many points the trace holds. */
    var size = 0
        private set

    val pxPerMs = width / (windowSeconds * 1000f)

    /** The time of the last point, in the Host's epoch milliseconds. */
    var anchor = 0L
        private set

    /** Whether the samples make a line at all: a run with none missing, as long as [SHORTEST]. */
    var drawn = false
        private set

    fun update(history: History) {
        size = 0
        drawn = spans(history)
        val kept = history.size - 1
        if (history.size == 0) return
        anchor = history.millisAt(if (kept > 0) kept - 1 else 0)
        val bucketMs = max(1_000L, (windowSeconds * 1000 / (width / pitch)).toLong())
        val oldest = anchor - (windowSeconds * 1000).toLong() - bucketMs * 2
        var bucket = Long.MIN_VALUE
        var most = Float.NaN
        var at = 0f
        for (i in 0 until kept) {
            val t = history.millisAt(i)
            if (t < oldest) continue
            // The last sample kept stands alone, exactly where the head rested on it.
            val b = if (i == kept - 1) Long.MAX_VALUE else t / bucketMs
            if (b != bucket) {
                if (bucket != Long.MIN_VALUE) put(at, most)
                bucket = b
                most = Float.NaN
            }
            val v = history.valueAt(i)
            if (!v.isNaN() && (most.isNaN() || v > most)) most = v
            at = -(anchor - t) * pxPerMs
        }
        if (bucket != Long.MIN_VALUE) put(at, most)
    }

    /** Traces the largest (or the smallest) of [histories] at each time; they are sampled together. */
    fun envelope(histories: List<History>, largest: Boolean) {
        size = 0
        drawn = false
        val times = histories.firstOrNull() ?: return
        drawn = spans(times)
        val count = histories.minOf { it.size }
        if (count == 0) return
        anchor = times.millisAt(times.size - 1)
        val bucketMs = max(1_000L, (windowSeconds * 1000 / (width / pitch)).toLong())
        var bucket = Long.MIN_VALUE
        for (i in 0 until count) {
            // Counted back from the newest, as a core that came later has fewer samples.
            val back = count - i
            val t = times.millisAt(times.size - back)
            if (t / bucketMs == bucket && i != count - 1) continue
            bucket = t / bucketMs
            var found = Float.NaN
            for (history in histories) {
                val v = history.valueAt(history.size - back)
                if (!v.isNaN() && (found.isNaN() || (if (largest) v > found else v < found))) found = v
            }
            put(-(anchor - t) * pxPerMs, found)
        }
    }

    private fun put(at: Float, v: Float) {
        if (size == x.size) {
            x = x.copyOf(size * 2)
            value = value.copyOf(size * 2)
        }
        x[size] = at
        value[size++] = v
    }

    private fun spans(history: History): Boolean {
        val least = SHORTEST / pxPerMs
        var start = -1
        for (i in 0 until history.size) {
            if (history.valueAt(i).isNaN()) {
                start = -1
            } else {
                if (start < 0) start = i
                if (history.millisAt(i) - history.millisAt(start) >= least) return true
            }
        }
        return false
    }
}

/**
 * Where on the Host's clock a chart's head stands at [now]: it walks from the last sample the
 * trace holds, [kept], to the [newest] over the gap between Snapshots, then rests there.
 */
internal fun headMillis(kept: Long, newest: Long, now: Double, cadenceSeconds: Float): Double {
    val walked = ((now - newest) / (cadenceSeconds * 1000.0)).coerceIn(0.0, 1.0)
    return kept + (newest - kept) * walked
}
