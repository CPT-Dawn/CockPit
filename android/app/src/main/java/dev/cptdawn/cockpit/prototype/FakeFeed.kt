package dev.cptdawn.cockpit.prototype

import dev.cptdawn.cockpit.Ram
import java.time.Duration
import java.time.Instant
import kotlin.math.PI
import kotlin.math.sin

/** The five tones of the bar feed, which alerts reuse. */
enum class Tone { OK, BUSY, WARN, CRITICAL, MUTED }

data class Disk(val mount: String, val usedBytes: Long, val totalBytes: Long, val readBytesPerSecond: Double, val writeBytesPerSecond: Double) {
    val usedFraction: Double get() = usedBytes.toDouble() / totalBytes
}

data class Track(val title: String, val artist: String, val album: String, val position: Duration, val length: Duration, val playing: Boolean)

data class Chip(val id: String, val label: String, val text: String, val tone: Tone)

sealed interface Row {
    val label: String
    val tone: Tone

    /** A usage window: [value] from 0 to 1, resetting at [until]. */
    data class Meter(override val label: String, val value: Double, val text: String, override val tone: Tone, val until: Instant?) : Row

    data class Text(override val label: String, val text: String, override val tone: Tone) : Row
}

data class Section(val id: String, val title: String, val rows: List<Row>)

/** The factory's bar feed as the Host relays it, with its stale flag. */
data class BarFeed(val glance: List<Chip>, val sections: List<Section>, val stale: Boolean)

data class Alert(val source: String, val tone: Tone, val text: String)

/** About ten minutes of one reading, oldest first, one point a second. */
typealias History = List<Double>

/** One Snapshot's worth of everything the CockPit shows, as the full UI will hold it. */
data class Sample(
    val time: Instant,
    val cpuLoadPercent: Double,
    val coreLoadPercent: List<Double>,
    val cpuTempC: Double,
    val gpuLoadPercent: Double,
    val gpuTempC: Double,
    val vramUsedBytes: Long,
    val vramTotalBytes: Long,
    val ram: Ram,
    val disks: List<Disk>,
    val uploadBytesPerSecond: Double,
    val downloadBytesPerSecond: Double,
    val uptime: Duration,
    val track: Track?,
    val feed: BarFeed,
    val alerts: List<Alert>,
    val cpuHistory: History,
    val gpuHistory: History,
    val ramHistory: History,
    val uploadHistory: History,
    val downloadHistory: History,
)

/**
 * A fake Snapshot stream, so prototypes run with no Host. Its readings start at the contract's
 * example (contract/examples/v1/full.json) and the factory's real bar feed, then drift gently
 * from tick to tick, one tick a second.
 */
object FakeFeed {
    const val HISTORY_POINTS = 600
    private const val GIB = 1_073_741_824L
    private const val RAM_TOTAL = 33_347_502_080L
    private const val RAM_USED = 20_752_302_080L
    private const val RAM_AVAILABLE = 12_595_200_000L
    private const val CORES = 16

    /** A wave that is 0 at tick 0, so the first sample is the contract example exactly. */
    private fun wave(tick: Long, period: Double, phase: Double = 0.0): Double =
        sin(2 * PI * tick / period + phase) - sin(phase)

    private fun cpu(tick: Long) = (37.5 + 12 * wave(tick, 47.0) + 5 * wave(tick, 13.0, 1.1) + 9 * wave(tick, 211.0, 0.5)).coerceIn(0.0, 100.0)

    private fun gpu(tick: Long) = (22.0 + 18 * wave(tick, 71.0, 0.4)).coerceIn(0.0, 100.0)

    private fun ramUsed(tick: Long) = RAM_USED + (600_000_000 * wave(tick, 180.0, 0.7)).toLong()

    private fun upload(tick: Long) = (180_000 + 50_000 * wave(tick, 23.0, 2.0) + 40_000 * wave(tick, 97.0, 1.0)).coerceAtLeast(0.0)

    private fun download(tick: Long) = (2_400_000 + 800_000 * wave(tick, 37.0, 0.3) + 500_000 * wave(tick, 151.0, 2.2)).coerceAtLeast(0.0)

    private fun history(tick: Long, reading: (Long) -> Double): History =
        (tick - HISTORY_POINTS + 1..tick).map(reading)

    /** Never below zero: no counter reports a negative rate. */
    private fun rate(base: Double, swing: Double) = (base + swing).coerceAtLeast(0.0)

    fun sample(tick: Long, now: Instant): Sample {
        val used = ramUsed(tick)
        // Fixed moments (usage-window resets) count from the stream's start, so they come closer each tick.
        val start = now.minusSeconds(tick)
        val cores = (0 until CORES).map { core ->
            (cpu(tick) + 28 * wave(tick, 9.0 + core % 5, core * 0.9)).coerceIn(1.0, 100.0)
        }
        return Sample(
            time = now,
            cpuLoadPercent = cpu(tick),
            coreLoadPercent = cores,
            cpuTempC = 91.4 + 1.2 * wave(tick, 29.0),
            gpuLoadPercent = gpu(tick),
            gpuTempC = 64.0 + 3 * wave(tick, 83.0),
            vramUsedBytes = 5_412 * 1_048_576L,
            vramTotalBytes = 8 * GIB,
            ram = Ram(totalBytes = RAM_TOTAL, usedBytes = used, availableBytes = RAM_AVAILABLE - (used - RAM_USED)),
            disks = listOf(
                Disk("/", 412 * GIB, 931 * GIB, rate(1_200_000.0, 500_000 * wave(tick, 19.0)), rate(3_800_000.0, 1_500_000 * wave(tick, 11.0, 1.5))),
                Disk("/home", 1_398 * GIB, 1_863 * GIB, 240_000.0, rate(90_000.0, 60_000 * wave(tick, 31.0))),
                Disk("/mnt/archive", 3_420 * GIB, 3_726 * GIB, 0.0, 0.0),
            ),
            uploadBytesPerSecond = upload(tick),
            downloadBytesPerSecond = download(tick),
            uptime = Duration.ofDays(3).plusHours(4).plusMinutes(12).plusSeconds(tick),
            track = Track(
                title = "Weightless",
                artist = "Marconi Union",
                album = "Weightless (Ambient Transmissions Vol. 2)",
                position = Duration.ofSeconds((143 + tick) % 488),
                length = Duration.ofSeconds(488),
                playing = true,
            ),
            feed = barFeed(start),
            alerts = listOf(
                Alert("cpu", Tone.WARN, "CPU 91 °C"),
                Alert("disk", Tone.WARN, "/mnt/archive 92 % full"),
                Alert("agy", Tone.CRITICAL, "agy weekly 99 %"),
                Alert("tablet", Tone.WARN, "Tablet battery 46 °C"),
            ),
            cpuHistory = history(tick, ::cpu),
            gpuHistory = history(tick, ::gpu),
            ramHistory = history(tick) { ramUsed(it).toDouble() / RAM_TOTAL * 100 },
            uploadHistory = history(tick, ::upload),
            downloadHistory = history(tick, ::download),
        )
    }

    /** `factory bar --json` as it ran on 2026-12-07, device and repo names made generic; resets count from [start]. */
    private fun barFeed(start: Instant): BarFeed {
        fun inAbout(hours: Long, minutes: Long) = start.plus(Duration.ofHours(hours).plusMinutes(minutes))
        fun text(label: String, text: String, tone: Tone) = Row.Text(label, text, tone)
        fun meter(label: String, value: Double, tone: Tone, until: Instant) =
            Row.Meter(label, value, "${Math.round(value * 100)}%", tone, until)
        return BarFeed(
            glance = listOf(
                Chip("claude", "Claude", "34%", Tone.OK),
                Chip("codex", "Codex", "45%", Tone.OK),
                Chip("agy", "agy", "99%", Tone.CRITICAL),
                Chip("factory", "Factory", "3 leads", Tone.BUSY),
                Chip("lab", "Lab", "3/3 phones · 0 emu · 2 stacks", Tone.BUSY),
                Chip("ci", "CI", "busy", Tone.BUSY),
            ),
            sections = listOf(
                Section("claude", "Claude", listOf(meter("5h", 0.15, Tone.OK, inAbout(3, 36)), meter("weekly", 0.34, Tone.OK, inAbout(40, 56)))),
                Section(
                    "codex", "Codex",
                    listOf(
                        meter("5h", 0.45, Tone.OK, inAbout(2, 30)),
                        meter("weekly", 0.31, Tone.OK, inAbout(138, 36)),
                        text("plan", "plus", Tone.MUTED),
                        text("reset credits", "none", Tone.MUTED),
                    ),
                ),
                Section(
                    "agy", "agy",
                    listOf(
                        text("Gemini Models", "5h 0% · weekly 0%", Tone.MUTED),
                        meter("5h", 0.0, Tone.OK, inAbout(4, 55)),
                        meter("weekly", 0.0, Tone.OK, inAbout(167, 55)),
                        text("Claude and GPT models", "5h 85% · weekly 99%", Tone.MUTED),
                        meter("5h", 0.85, Tone.WARN, inAbout(3, 1)),
                        meter("weekly", 0.99, Tone.CRITICAL, inAbout(155, 50)),
                    ),
                ),
                Section(
                    "factory", "Factory",
                    listOf(
                        text("batch12", "waiting: ci PeekaBus#1206", Tone.MUTED),
                        text("s11-hook", "working", Tone.BUSY),
                        text("sweep2", "working", Tone.BUSY),
                        text("wait", "w6C:p1 on lead lead-sweep2", Tone.MUTED),
                        text("wait", "w6C:p1 on lead lead-s11-hook", Tone.MUTED),
                        text("wait", "w6C:p1 on lead lead-batch12", Tone.MUTED),
                        text("wait", "lead-batch12 on ci PeekaBus#1206", Tone.MUTED),
                        text("steward", "running", Tone.OK),
                    ),
                ),
                Section(
                    "lab", "Lab",
                    listOf(
                        text("PHONE-1", "leased to factory-sweep2-t1199", Tone.BUSY),
                        text("PHONE-2", "ready", Tone.OK),
                        text("PHONE-3", "leased to factory-sweep2-t1202", Tone.BUSY),
                        text("stack slot 0", "up, factory-sweep2-t1202", Tone.BUSY),
                        text("stack slot 1", "up, factory-sweep2-t1199", Tone.BUSY),
                        text("stack slots 2-6", "down, free", Tone.MUTED),
                        text("queue", "empty", Tone.MUTED),
                        text("room", "emulators 0 of 2 · 10.3 GB free for a lead", Tone.MUTED),
                    ),
                ),
                Section(
                    "ci", "CI",
                    listOf(
                        Row.Meter("runners", 0.2, "2/10 busy, 5 missing", Tone.WARN, null),
                        text("queue", "none queued", Tone.MUTED),
                        text("PeekaBus#1200", "passing", Tone.OK),
                        text("PeekaBus#1203", "passing", Tone.OK),
                        text("PeekaBus#1206", "pending", Tone.BUSY),
                        text("PeekaBus#1208", "pending", Tone.BUSY),
                        text("PeekaBus main", "green 051bd8a", Tone.OK),
                        text("Factory main", "green 099a39c", Tone.OK),
                    ),
                ),
            ),
            stale = false,
        )
    }
}
