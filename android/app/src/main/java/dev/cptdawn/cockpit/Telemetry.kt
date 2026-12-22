package dev.cptdawn.cockpit

import dev.cptdawn.cockpit.Row as FeedRow
import java.time.Duration
import java.time.Instant

/** How much of each reading's past the panel keeps and draws. */
val HISTORY_WINDOW: Duration = Duration.ofMinutes(5)

/**
 * The system readings as the panel draws them: each one's history over [window], and the glide
 * its instrument follows toward the latest Snapshot. Fed on the UI thread as Snapshots arrive and
 * stepped by the stage's drawing thread, which reads it under this object's lock; it holds no Compose state.
 */
class Telemetry(private val window: Duration = HISTORY_WINDOW) {
    /** CPU load, 0 to 1. */
    val cpu = Reading(window)
    val cpuTemperature = Reading(window)

    /** RAM in use, 0 to 1 of the total. */
    val ram = Reading(window)

    /** RAM in use and still available, in bytes: their readouts count on their own, whatever the total does. */
    val ramUsed = Reading(window)
    val ramAvailable = Reading(window)

    /** GPU load, 0 to 1. */
    val gpu = Reading(window)
    val gpuTemperature = Reading(window)

    /** VRAM in use, 0 to 1 of the total. */
    val vram = Reading(window)

    /** VRAM in use, in bytes. */
    val vramUsed = Reading(window)

    /** Network bytes a second, all links together. */
    val receive = Reading(window)
    val transmit = Reading(window)

    /** Disk bytes a second over every device (see [heard]). */
    val read = Reading(window)
    val write = Reading(window)

    /** The ceilings the network and disk graphs scale to: a round number above their history, eased so a graph never jumps. */
    val networkScale = Glide(stiffness = 8f, initial = MIN_SCALE)
    val diskScale = Glide(stiffness = 8f, initial = MIN_SCALE)

    private val coreGlides = ArrayList<Glide>()
    private val coreHistoryList = ArrayList<History>()

    /** Each logical core's load, 0 to 1, in the Host's order. */
    val cores: List<Glide> get() = coreGlides

    /** Each logical core's load over [window], in the Host's order. */
    val coreHistories: List<History> get() = coreHistoryList

    private val meterGlides = LinkedHashMap<Long, Glide>()

    /** Where the playing track has got to, for the media panel's playback bar. */
    val playback = Playback()

    /** The sound deck's glow in the playing track's colours. */
    val glow = AlbumGlow()

    /** The glide the usage bar of the feed's [row]th row in its [section]th section follows; null where that row is not a meter. */
    fun feedMeter(section: Int, row: Int): Glide? = meterGlides[meterKey(section, row)]

    /** The Host's time of the newest Snapshot heard, null before any. */
    var heardAt: Instant? = null
        private set

    /** When that Snapshot arrived, on the frame clock's nanosecond timeline. */
    var heardNanos = 0L
        private set

    /** The last few gaps between Snapshots on the Host's clock, in seconds, newest last. */
    private val gaps = ArrayDeque<Float>()

    /** Whether the newest Snapshot heard came while the PC was in use, when the Host sends at its cadence. */
    private var heardActive = false

    /**
     * The gap between Snapshots, measured from their own times: the middle one of the last few, so
     * one late or missed Snapshot does not stretch the glides. Every instrument eases from its old
     * value to a new one over it, so the panel moves on as steadily as the Snapshots come.
     */
    val cadence: Float
        get() = if (gaps.isEmpty()) DEFAULT_CADENCE else gaps.sorted()[(gaps.size - 1) / 2]

    /** Counts the Snapshots heard, so a drawing can rebuild what it caches only when there is a new one. */
    var generation = 0
        private set

    /**
     * Takes the readings of a new Snapshot, which arrived at [nanos] on the frame clock's timeline.
     * The same Snapshot again (the clock ticking between them) changes nothing. One from before the
     * newest means the Host's clock stepped back: every instrument still heads for it, and each
     * history drops what now lies in its future.
     */
    @Synchronized
    fun heard(readings: Screen.Readings, nanos: Long = System.nanoTime()) {
        val at = readings.generatedAt
        if (at == heardAt) return
        val active = readings.presence == Presence.ACTIVE
        heardAt?.let { before ->
            val gap = Duration.between(before, at).toMillis() / 1000f
            // A clock stepped back gives no gap; one late Snapshot gives a long one, which the median passes over.
            // Only a gap between two Snapshots in use is a beat: Standby sends on news alone, and a gap
            // longer than the Host's slowest cadence is a quiet stretch (a sleep, a lost link), so the
            // first Snapshot after one glides over the cadence before it.
            if (gap > 0f && gap <= MAX_CADENCE && active && heardActive) {
                gaps.addLast(gap.coerceAtLeast(MIN_CADENCE))
                if (gaps.size > CADENCE_SAMPLES) gaps.removeFirst()
            }
        }
        heardAt = at
        heardActive = active
        val over = cadence
        heardNanos = nanos
        generation++
        cpu.heard(at, readings.cpuLoadPercent?.div(100), over)
        cpuTemperature.heard(at, readings.cpuTemperatureCelsius, over)
        ram.heard(at, readings.ram?.let { it.usedBytes.toDouble() / it.totalBytes.coerceAtLeast(1) }, over)
        ramUsed.heard(at, readings.ram?.usedBytes?.toDouble(), over)
        ramAvailable.heard(at, readings.ram?.availableBytes?.toDouble(), over)
        gpu.heard(at, readings.gpu?.loadPercent?.div(100), over)
        gpuTemperature.heard(at, readings.gpu?.temperatureCelsius, over)
        vram.heard(at, readings.gpu?.let { gpu -> gpu.vramUsedBytes?.let { used -> gpu.vramTotalBytes?.takeIf { it > 0 }?.let { used.toDouble() / it } } }, over)
        vramUsed.heard(at, readings.gpu?.vramUsedBytes?.toDouble(), over)
        receive.heard(at, readings.network?.receiveBytesPerSecond, over)
        transmit.heard(at, readings.network?.transmitBytesPerSecond, over)
        heardCores(at, readings.coreLoadPercent, over)
        heardDisks(at, readings.disks, over)
        heardFeed(readings.feed, over)
        playback.heard(readings.track, nanos)
        glow.heard(readings.track)
        networkScale.aim(niceCeiling(maxOf(receive.history.max(), transmit.history.max())))
        diskScale.aim(niceCeiling(maxOf(read.history.max(), write.history.max())))
    }

    /** Moves every glide on by [seconds] of frame time. */
    @Synchronized
    fun step(seconds: Float) {
        for (reading in fixed) reading.glide.step(seconds)
        for (core in coreGlides) core.step(seconds)
        for (meter in meterGlides.values) meter.step(seconds)
        networkScale.step(seconds)
        diskScale.step(seconds)
        playback.step(seconds)
        glow.step(seconds)
    }

    private val fixed = listOf(cpu, cpuTemperature, ram, ramUsed, ramAvailable, gpu, gpuTemperature, vram, vramUsed, receive, transmit, read, write)

    private fun heardCores(at: Instant, loads: List<Double>?, over: Float) {
        if (loads == null) {
            // Left out of this Snapshot: each core keeps its history with a gap, and eases to zero.
            for (i in coreGlides.indices) {
                coreHistoryList[i].add(at, null)
                coreGlides[i].aim(0f, over = over)
            }
            return
        }
        while (coreGlides.size > loads.size) {
            coreGlides.removeAt(coreGlides.size - 1)
            coreHistoryList.removeAt(coreHistoryList.size - 1)
        }
        while (coreGlides.size < loads.size) {
            coreGlides.add(Glide())
            coreHistoryList.add(History(window))
        }
        loads.forEachIndexed { i, load ->
            val share = drawable(load / 100)
            coreHistoryList[i].add(at, share)
            // Each core starts a little after the one before, so a spike ripples round the ring, and
            // arrives as soon after as it started: all of them are there by the gap's end.
            val delay = minOf(i * CORE_STAGGER, over / 4)
            coreGlides[i].aim(share?.toFloat() ?: 0f, delaySeconds = delay, over = over - delay)
        }
    }

    private fun heardDisks(at: Instant, disks: List<Disk>?, over: Float) {
        // Left out of this Snapshot, the totals keep their history with a gap.
        val (reading, writing) = disks?.let(::diskTotals) ?: (null to null)
        read.heard(at, reading, over)
        write.heard(at, writing, over)
    }

    private fun heardFeed(feed: BarFeed?, over: Float) {
        // A feed left out keeps its bars where they were until it is back.
        if (feed == null) return
        val seen = HashSet<Long>()
        feed?.sections?.forEachIndexed { s, section ->
            section.rows.forEachIndexed { r, row ->
                if (row is FeedRow.Meter) {
                    val key = meterKey(s, r)
                    seen += key
                    // A new bar fills in from empty; a known one eases from where it was.
                    meterGlides.getOrPut(key) { Glide() }.aim(drawable(row.value)?.toFloat()?.coerceIn(0f, 1f) ?: 0f, over = over)
                }
            }
        }
        meterGlides.keys.retainAll(seen)
    }

    private fun meterKey(section: Int, row: Int) = (section.toLong() shl 32) or row.toLong()

    private companion object {
        const val CORE_STAGGER = 0.008f

        /** The gap assumed before two Snapshots have shown one: the Host's default cadence (its `cadence_ms`, 2000). */
        const val DEFAULT_CADENCE = 2f
        /** The shortest gap taken, so a glide always has some time. */
        const val MIN_CADENCE = 0.05f

        /** The longest gap that can be a beat: the Host's slowest cadence (its `cadence_ms` at most 60000). */
        const val MAX_CADENCE = 60f

        /** How many gaps the cadence is the middle of. */
        const val CADENCE_SAMPLES = 5
    }
}

/** The read and write bytes a second of every disk together; null where no disk reports one. The Host lists each device once. */
fun diskTotals(disks: List<Disk>): Pair<Double?, Double?> {
    val read = disks.mapNotNull { it.readBytesPerSecond }.takeIf { it.isNotEmpty() }?.sum()
    val write = disks.mapNotNull { it.writeBytesPerSecond }.takeIf { it.isNotEmpty() }?.sum()
    return read to write
}

/**
 * The largest magnitude an instrument draws: a petabyte a second. A Snapshot may carry any finite
 * number, but past this a spring or a scale in Float arithmetic would overflow to infinity; the
 * readouts still print the Snapshot's own number.
 */
const val DRAW_LIMIT = 1e15f

/** [value] as an instrument can draw it: held within [DRAW_LIMIT], null when it is no number. */
fun drawable(value: Double?): Double? =
    value?.takeUnless { it.isNaN() }?.coerceIn(-DRAW_LIMIT.toDouble(), DRAW_LIMIT.toDouble())

/** The smallest bytes-a-second ceiling a rate graph scales to, so a quiet link draws as quiet. */
const val MIN_SCALE = 10_000f

/** The round number (1, 2 or 5 times a power of ten) at or above [value], never below [MIN_SCALE] nor above [DRAW_LIMIT]. */
fun niceCeiling(value: Float): Float {
    if (value.isNaN() || value <= MIN_SCALE) return MIN_SCALE
    if (value >= DRAW_LIMIT) return DRAW_LIMIT
    var power = 1.0
    while (power * 10 <= value) power *= 10
    val ceiling = when {
        value <= power -> power
        value <= 2 * power -> 2 * power
        value <= 5 * power -> 5 * power
        else -> 10 * power
    }
    return ceiling.toFloat()
}

/** One reading the panel draws: its history and the glide its instrument follows. */
class Reading(window: Duration) {
    val history = History(window)
    val glide = Glide()

    /** The newest sample, or null when the Host left it out. */
    var latest: Float? = null
        private set

    /** Takes [value], sampled at [at], and eases the glide to it [over] that many seconds. */
    internal fun heard(at: Instant, value: Double?, over: Float) {
        val shown = drawable(value)
        history.add(at, shown)
        latest = shown?.toFloat()
        // A reading that went missing eases to zero; its readout says it is unknown.
        glide.aim(latest ?: 0f, over = over)
    }
}

/**
 * One reading's recent samples, oldest first, timed by the Host: about the last [window] of them.
 * A sample the Host left out is kept as NaN, so a graph shows the gap. Samples come every 2 s by
 * default, so the ring starts with room for 34 minutes of them and doubles if they come faster.
 */
class History(val window: Duration = HISTORY_WINDOW, capacity: Int = 1_024) {
    private var times = LongArray(capacity.coerceAtLeast(2))
    private var values = FloatArray(capacity.coerceAtLeast(2))
    private var first = 0

    var size = 0
        private set

    /**
     * Adds a sample taken at [at] and drops those older than [window] before it. A sample at or
     * before the newest means the Host's clock stepped back: the samples from then on are dropped
     * first, so time runs forward through the history.
     */
    fun add(at: Instant, value: Double?) {
        val millis = at.toEpochMilli()
        while (size > 0 && times[index(size - 1)] >= millis) size--
        if (size == times.size) grow()
        val slot = index(size)
        times[slot] = millis
        values[slot] = value?.toFloat() ?: Float.NaN
        size++
        val oldest = millis - window.toMillis()
        while (size > 0 && times[first] < oldest) drop()
    }

    /** Drops every sample. */
    fun clear() {
        first = 0
        size = 0
    }

    fun timeAt(i: Int): Instant = Instant.ofEpochMilli(millisAt(i))

    /** The [i]th sample's time in the Host's epoch milliseconds, oldest first. */
    fun millisAt(i: Int): Long = times[index(i)]

    /** The [i]th sample, oldest first; NaN where the Host left it out. */
    fun valueAt(i: Int): Float = values[index(i)]

    /** The smallest sample kept, NaN when there is none. */
    fun min(): Float {
        var least = Float.NaN
        for (i in 0 until size) {
            val v = valueAt(i)
            if (!v.isNaN() && (least.isNaN() || v < least)) least = v
        }
        return least
    }

    /** The largest sample kept, NaN when there is none. */
    fun max(): Float {
        var most = Float.NaN
        for (i in 0 until size) {
            val v = valueAt(i)
            if (!v.isNaN() && (most.isNaN() || v > most)) most = v
        }
        return most
    }

    private fun index(i: Int) = (first + i) % times.size

    private fun drop() {
        first = (first + 1) % times.size
        size--
    }

    private fun grow() {
        val oldTimes = times
        val oldValues = values
        times = LongArray(oldTimes.size * 2)
        values = FloatArray(oldValues.size * 2)
        for (i in 0 until size) {
            times[i] = oldTimes[(first + i) % oldTimes.size]
            values[i] = oldValues[(first + i) % oldValues.size]
        }
        first = 0
    }
}
