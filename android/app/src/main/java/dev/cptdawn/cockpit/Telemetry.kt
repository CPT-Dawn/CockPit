package dev.cptdawn.cockpit

import java.time.Duration
import java.time.Instant

/** How much of each reading's past the panel keeps and draws. */
val HISTORY_WINDOW: Duration = Duration.ofMinutes(10)

/**
 * The system readings as the panel draws them: each one's history over [window], and the glide
 * its instrument follows toward the latest Snapshot. Fed on the UI thread as Snapshots arrive and
 * stepped by the panel's frame clock; drawing reads it, so it holds no Compose state.
 */
class Telemetry(private val window: Duration = HISTORY_WINDOW) {
    /** CPU load, 0 to 1. */
    val cpu = Reading(window, dampingRatio = 0.9f, stiffness = 90f)
    val cpuTemperature = Reading(window, stiffness = 60f)

    /** RAM in use, 0 to 1 of the total. */
    val ram = Reading(window, stiffness = 60f)

    /** GPU load, 0 to 1. */
    val gpu = Reading(window, dampingRatio = 0.9f, stiffness = 80f)
    val gpuTemperature = Reading(window, stiffness = 60f)

    /** VRAM in use, 0 to 1 of the total. */
    val vram = Reading(window, stiffness = 60f)

    /** Network bytes a second, all links together. */
    val receive = Reading(window, stiffness = 150f)
    val transmit = Reading(window, stiffness = 150f)

    /** Disk bytes a second over every device (see [heard]). */
    val read = Reading(window, stiffness = 150f)
    val write = Reading(window, stiffness = 150f)

    /** The ceilings the network and disk graphs scale to: a round number above their history, eased so a graph never jumps. */
    val networkScale = Glide(stiffness = 8f, initial = MIN_SCALE)
    val diskScale = Glide(stiffness = 8f, initial = MIN_SCALE)

    private val coreGlides = ArrayList<Glide>()

    /** Each logical core's load, 0 to 1, in the Host's order. */
    val cores: List<Glide> get() = coreGlides

    private val diskReadings = LinkedHashMap<String, DiskTelemetry>()

    /** Each disk's rates by mount point, in the Host's order. */
    val disks: Map<String, DiskTelemetry> get() = diskReadings

    /** The Host's time of the newest Snapshot heard, null before any. */
    var heardAt: Instant? = null
        private set

    /** When that Snapshot arrived, on the frame clock's nanosecond timeline. */
    var heardNanos = 0L
        private set

    /** Counts the Snapshots heard, so a drawing can rebuild what it caches only when there is a new one. */
    var generation = 0
        private set

    /**
     * Takes the readings of a new Snapshot, which arrived at [nanos] on the frame clock's timeline.
     * The same Snapshot again (the clock ticking between them) or an older one changes nothing.
     */
    fun heard(readings: Screen.Readings, nanos: Long = System.nanoTime()) {
        val at = readings.generatedAt
        heardAt?.let { if (!at.isAfter(it)) return }
        heardAt = at
        heardNanos = nanos
        generation++
        cpu.heard(at, readings.cpuLoadPercent?.div(100))
        cpuTemperature.heard(at, readings.cpuTemperatureCelsius)
        ram.heard(at, readings.ram?.let { it.usedBytes.toDouble() / it.totalBytes.coerceAtLeast(1) })
        gpu.heard(at, readings.gpu?.loadPercent?.div(100))
        gpuTemperature.heard(at, readings.gpu?.temperatureCelsius)
        vram.heard(at, readings.gpu?.let { gpu -> gpu.vramUsedBytes?.let { used -> gpu.vramTotalBytes?.takeIf { it > 0 }?.let { used.toDouble() / it } } })
        receive.heard(at, readings.network?.receiveBytesPerSecond)
        transmit.heard(at, readings.network?.transmitBytesPerSecond)
        heardCores(readings.coreLoadPercent.orEmpty())
        heardDisks(at, readings.disks.orEmpty())
        networkScale.aim(niceCeiling(maxOf(receive.history.max(), transmit.history.max())))
        diskScale.aim(niceCeiling(maxOf(read.history.max(), write.history.max())))
    }

    /** Moves every glide on by [seconds] of frame time. */
    fun step(seconds: Float) {
        for (reading in fixed) reading.glide.step(seconds)
        for (core in coreGlides) core.step(seconds)
        for (disk in diskReadings.values) disk.step(seconds)
        networkScale.step(seconds)
        diskScale.step(seconds)
    }

    private val fixed = listOf(cpu, cpuTemperature, ram, gpu, gpuTemperature, vram, receive, transmit, read, write)

    private fun heardCores(loads: List<Double>) {
        while (coreGlides.size > loads.size) coreGlides.removeAt(coreGlides.size - 1)
        while (coreGlides.size < loads.size) coreGlides.add(Glide(stiffness = 150f))
        // Each core starts a little after the one before, so a spike ripples round the ring.
        loads.forEachIndexed { i, load -> coreGlides[i].aim((load / 100).toFloat(), delaySeconds = i * CORE_STAGGER) }
    }

    private fun heardDisks(at: Instant, disks: List<Disk>) {
        diskReadings.keys.retainAll(disks.map { it.mountPoint }.toSet())
        for (disk in disks) {
            diskReadings.getOrPut(disk.mountPoint) { DiskTelemetry(window) }.heard(at, disk)
        }
        // Two mounts of one device (subvolumes, bind mounts) report the same rates; count each device once.
        val devices = disks.distinctBy { Triple(it.totalBytes, it.readBytesPerSecond, it.writeBytesPerSecond) }
        read.heard(at, devices.mapNotNull { it.readBytesPerSecond }.takeIf { it.isNotEmpty() }?.sum())
        write.heard(at, devices.mapNotNull { it.writeBytesPerSecond }.takeIf { it.isNotEmpty() }?.sum())
    }

    private companion object {
        const val CORE_STAGGER = 0.008f
    }
}

/** The smallest bytes-a-second ceiling a rate graph scales to, so a quiet link draws as quiet. */
const val MIN_SCALE = 10_000f

/** The round number (1, 2 or 5 times a power of ten) at or above [value], never below [MIN_SCALE]. */
fun niceCeiling(value: Float): Float {
    if (value.isNaN() || value <= MIN_SCALE) return MIN_SCALE
    var power = 1f
    while (power * 10 <= value) power *= 10
    return when {
        value <= power -> power
        value <= 2 * power -> 2 * power
        value <= 5 * power -> 5 * power
        else -> 10 * power
    }
}

/** One reading the panel draws: its history and the glide its instrument follows. */
class Reading(window: Duration, dampingRatio: Float = 1f, stiffness: Float = 120f) {
    val history = History(window)
    val glide = Glide(dampingRatio, stiffness)

    /** The newest sample, or null when the Host left it out. */
    var latest: Float? = null
        private set

    internal fun heard(at: Instant, value: Double?) {
        history.add(at, value)
        latest = value?.toFloat()
        // A reading that went missing eases to zero; its readout says it is unknown.
        glide.aim(latest ?: 0f)
    }
}

/** One disk's read and write rates, and the ceiling its small graph scales to. */
class DiskTelemetry(window: Duration) {
    val read = Reading(window, stiffness = 150f)
    val write = Reading(window, stiffness = 150f)
    val scale = Glide(stiffness = 8f, initial = MIN_SCALE)

    internal fun heard(at: Instant, disk: Disk) {
        read.heard(at, disk.readBytesPerSecond)
        write.heard(at, disk.writeBytesPerSecond)
        scale.aim(niceCeiling(maxOf(read.history.max(), write.history.max())))
    }

    internal fun step(seconds: Float) {
        read.glide.step(seconds)
        write.glide.step(seconds)
        scale.step(seconds)
    }
}

/**
 * One reading's recent samples, oldest first, timed by the Host: about the last [window] of them.
 * A sample the Host left out is kept as NaN, so a graph shows the gap. Samples come at about one
 * a second, so the store is a fixed ring that never grows.
 */
class History(val window: Duration = HISTORY_WINDOW, capacity: Int = 1_024) {
    private val times = LongArray(capacity)
    private val values = FloatArray(capacity)
    private var first = 0

    var size = 0
        private set

    /** Adds a sample taken at [at] and drops those older than [window] before it. A sample no later than the newest is ignored. */
    fun add(at: Instant, value: Double?) {
        val millis = at.toEpochMilli()
        if (size > 0 && millis <= times[index(size - 1)]) return
        if (size == times.size) drop()
        val slot = index(size)
        times[slot] = millis
        values[slot] = value?.toFloat() ?: Float.NaN
        size++
        val oldest = millis - window.toMillis()
        while (size > 0 && times[first] < oldest) drop()
    }

    fun timeAt(i: Int): Instant = Instant.ofEpochMilli(millisAt(i))

    /** The [i]th sample's time in the Host's epoch milliseconds, oldest first. */
    fun millisAt(i: Int): Long = times[index(i)]

    /** The [i]th sample, oldest first; NaN where the Host left it out. */
    fun valueAt(i: Int): Float = values[index(i)]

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
}
