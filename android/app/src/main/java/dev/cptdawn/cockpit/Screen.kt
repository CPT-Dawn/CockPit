package dev.cptdawn.cockpit

import java.time.Instant
import kotlin.math.roundToInt
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** The Snapshot version this app reads; see contract/snapshot.v1.schema.json. */
const val SNAPSHOT_VERSION = 1L

/** What the CockPit shows. The link and its Snapshots decide it through [after]. */
sealed interface Screen {
    /** No link to the Host, or none yet: the screen stays black. */
    data object LinkLost : Screen

    /**
     * The latest v1 Snapshot. A reading the Host left out is null, and so is a rate the Host
     * cannot give yet because it has only one sample.
     */
    data class Readings(
        /** The Host's time now; see [HostClock] and [at]. */
        val time: Instant,
        val cpuLoadPercent: Double?,
        val ram: Ram?,
        /** Each logical core's load, in the Host's order. */
        val coreLoadPercent: List<Double>? = null,
        val cpuTemperatureCelsius: Double? = null,
        /** Null on a PC without an NVIDIA GPU. */
        val gpu: Gpu? = null,
        val disks: List<Disk>? = null,
        val network: Network? = null,
        val uptimeSeconds: Long? = null,
        /** The PC's zone, for the clock and date; null when the Host sent none. */
        val utcOffset: ZoneOffset? = null,
        val track: Track? = null,
        /** The factory's bar feed; null until the Host has one. */
        val feed: BarFeed? = null,
        /** When the Host generated the Snapshot. [time] starts there and runs on with the Host's clock. */
        val generatedAt: Instant = time,
        /** What the Host calls out, critical first; empty is all clear. See [called] for all of them. */
        val alerts: List<Alert> = emptyList(),
        /** Whether someone is at the PC; a Host that sends none counts as active. */
        val presence: Presence = Presence.ACTIVE,
        /** What the tablet calls out about itself (its battery); see [withTablet]. */
        val tabletAlerts: List<Alert> = emptyList(),
        /** The tablet's own battery, for its icon; null until Android has reported it. See [withTablet]. */
        val tabletBattery: TabletBattery? = null,
        /** The lines the Host judges its alerts by; its defaults when it sent none. */
        val thresholds: Thresholds = Thresholds(),
        /** The PC's backlight, 0 to 1, which the tablet's brightness follows; null keeps the tablet's own. */
        val pcBacklight: Double? = null,
        /** The PC's fans; null on a PC without fan control, which then gets no fan Control. */
        val fans: Fans? = null,
        /** The Host's answer to the last Command on this link; null before the first. */
        val answer: Answer? = null,
        /** The PC's sound; null when the Host sent none (no default output, or an older Host). */
        val sound: Sound? = null,
    ) : Screen {
        /** Everything called out, the Host's and the tablet's own: critical first, else in order. */
        val called: List<Alert>
            get() = (alerts + tabletAlerts).criticalFirst()
    }

    /** The Host speaks a Snapshot version this app does not know, written as it came. */
    data class UpdateApp(val version: String) : Screen
}

/**
 * The alert thresholds of the Host's config, as its Snapshots carry them, so the gauges change
 * tone where the alerts arise. Each defaults to the Host's own default.
 */
data class Thresholds(
    val cpuWarnCelsius: Double = 90.0,
    val cpuCriticalCelsius: Double = 95.0,
    val gpuWarnCelsius: Double = 80.0,
    val gpuCriticalCelsius: Double = 90.0,
    /** RAM warns with less than this available, in units of 2^30 bytes. */
    val ramAvailableBelowGib: Double = 2.0,
)

/** The Fan mode, as Linuwu-Sense holds it: the firmware's own curve, or both fans pinned at full speed. */
enum class FanMode { AUTO, MAX }

/** The PC's fans: [mode] is null for a custom speed set elsewhere, a speed null when the Host could not read it. */
data class Fans(val mode: FanMode?, val cpuRpm: Int?, val gpuRpm: Int?)

/** The PC's sound deck as the Host follows it: [output] is null without a default output, [mic] without a capture source, [camera] without a camera. */
data class Sound(val output: Output?, val mic: Mic? = null, val camera: Camera? = null)

/** Every capture source at once: [muted] only while each one is, and [recording] while any app records from one. */
data class Mic(val muted: Boolean, val recording: Boolean)

/** The PC's USB camera: [on] unless the Host has turned it off for real, [inUse] while some app holds a video device open. */
data class Camera(val on: Boolean, val inUse: Boolean)

/** The PC's default output: its [name] ("Headphones"), its [volume] from 0 to 1, and whether it is [muted]. */
data class Output(val name: String, val volume: Double, val muted: Boolean)

/** The Host's answer to a Command: [id] is the Command's, null when its line carried none; [error] says why it failed. */
data class Answer(val id: String?, val ok: Boolean, val error: String?)

/** Whether someone is at the PC, as the Host learns it from Wayland and logind. */
enum class Presence { ACTIVE, IDLE, LOCKED }

/** What the tablet shows. */
enum class View {
    FULL,

    /** Clock, glances and alerts, dimmed, while the PC is idle or locked. */
    STANDBY,

    /** No link to the Host (the PC asleep, off, or unplugged): black at minimum brightness, until the screen goes off (see [Kiosk.shows]). */
    BLACK,
    UPDATE_APP,
}

/** The darkest Standby's backlight gets, of 255, where the tablet's own setting is brighter still. */
private const val STANDBY_FLOOR = 2

/** The share of the full view's light Standby gives. */
private const val STANDBY_SHARE = 1f / 3

/** The most Standby's shade takes off, so its clock still reads on the dimmest backlight. */
private const val STANDBY_DEEPEST_SHADE = 0.5f

/**
 * Standby's backlight: a third of [own], but no darker than [STANDBY_FLOOR], and always a step
 * below [own], so at 2 it is 1. At 1 or 0 it is [own] itself, as nothing darker is sure to stay
 * lit; its shade dims Standby there instead (see [scrim]).
 */
private fun standby(own: Int): Int = if (own <= 1) own else maxOf((own * STANDBY_SHARE).roundToInt(), minOf(STANDBY_FLOOR, own - 1))

/** The tablet's darkest backlight while it follows the PC's: where the PC's 0 % puts it. */
private const val FOLLOWED_FLOOR = 0.15f

/**
 * The tablet's brightness for the PC's backlight [pc], 0 to 1: 15 % + 85 % of it, linear and
 * unrounded, so the PC's 0 % gives 15 %, its 1 % 15.85 %, its 50 % 57.5 % and its 100 % 100 %.
 */
private fun followed(pc: Double): Float = FOLLOWED_FLOOR + (1 - FOLLOWED_FLOOR) * pc.coerceIn(0.0, 1.0).toFloat()

/** Standby's backlight while the tablet follows the PC at [level]: a third of it, but never below 15 %. */
private fun standbyFollowed(level: Float): Float = maxOf(level * STANDBY_SHARE, FOLLOWED_FLOOR)

/**
 * The window's brightness for this view, from 0 to 1, or -1 to leave the backlight to the
 * tablet's own setting (Android's BRIGHTNESS_OVERRIDE_NONE). [own] is that setting, 0 to 255:
 * Standby takes a third of it, so it always dims, however the owner set the tablet. With the
 * PC's backlight [pc] (0 to 1) the tablet follows the PC instead (see [followed]), never below
 * 15 %: Standby's backlight takes a third of that level down to 15 %, and its shade the rest (see [scrim]).
 */
fun View.brightness(own: Int, pc: Double? = null): Float {
    val level = pc?.let(::followed)
    return when (this) {
        View.FULL -> level ?: -1f
        View.UPDATE_APP -> -1f
        View.STANDBY -> level?.let(::standbyFollowed) ?: (standby(own.coerceIn(0, 255)) / 255f)
        View.BLACK -> 0f
    }
}

/**
 * How opaque a black shade over this view is, from 0 to 1: Standby's makes up the dimming its
 * backlight cannot give on the tablet's lowest settings, or below the 15 % it keeps while it
 * follows the PC's backlight [pc], down to a third of the full view's light but taking off at
 * most half. [own] is the tablet's setting, 0 to 255.
 */
fun View.scrim(own: Int, pc: Double? = null): Float {
    if (this != View.STANDBY) return 0f
    val backlit = if (pc != null) {
        val level = followed(pc)
        standbyFollowed(level) / level
    } else {
        val setting = own.coerceIn(0, 255)
        if (setting == 0) 1f else standby(setting).toFloat() / setting
    }
    return (1 - STANDBY_SHARE / backlit).coerceIn(0f, STANDBY_DEEPEST_SHADE)
}

/** The window's brightness for this screen's view, following the PC's backlight when its Snapshot carries one. */
fun Screen.brightness(own: Int): Float = view.brightness(own, (this as? Screen.Readings)?.pcBacklight)

/** The shade over this screen's view, following the PC's backlight when its Snapshot carries one. */
fun Screen.scrim(own: Int): Float = view.scrim(own, (this as? Screen.Readings)?.pcBacklight)

/** The view for this screen: Standby while the PC is idle or locked, black without a link. */
val Screen.view: View
    get() =
        when (this) {
            Screen.LinkLost -> View.BLACK
            is Screen.UpdateApp -> View.UPDATE_APP
            is Screen.Readings -> if (presence == Presence.ACTIVE) View.FULL else View.STANDBY
        }

data class Ram(val totalBytes: Long, val usedBytes: Long, val availableBytes: Long)

/**
 * A reading called out in its [tone]: see the glossary's Alert. [source] names what raised it
 * and stays the same while it lasts, so its pill keeps its place and arrives only once.
 */
data class Alert(val tone: Tone, val text: String, val source: String = text)

/** The alerts in the order every view shows them: the critical ones first, each tone in its own order. */
fun List<Alert>.criticalFirst(): List<Alert> = sortedBy { if (it.tone == Tone.CRITICAL) 0 else 1 }

/** The tablet's battery as its icon shows it: [tone] by its battery Alerts (OK when it has none), [charging] only while it charges, not once full, and its [level] in percent, null when Android gave none. */
data class TabletBattery(val tone: Tone, val charging: Boolean, val level: Int? = null)

/** The screen with the tablet's own [alerts] and [battery] in place of the ones it had: only readings show them. */
fun Screen.withTablet(alerts: List<Alert>, battery: TabletBattery? = null): Screen = if (this is Screen.Readings) copy(tabletAlerts = alerts, tabletBattery = battery) else this

data class Gpu(val loadPercent: Double?, val vramUsedBytes: Long?, val vramTotalBytes: Long?, val temperatureCelsius: Double?)

/** One filesystem; its rates are the I/O of the device under it. */
data class Disk(
    val mountPoint: String,
    val totalBytes: Long,
    val usedBytes: Long,
    val availableBytes: Long,
    val readBytesPerSecond: Double?,
    val writeBytesPerSecond: Double?,
)

/** All physical links together. */
data class Network(val receiveBytesPerSecond: Double?, val transmitBytesPerSecond: Double?)

/** What happens on the link to the Host. */
sealed interface LinkEvent {
    data object Connected : LinkEvent

    /** One line of the Host's stream, which should hold one Snapshot. */
    data class Line(val text: String) : LinkEvent

    data object Lost : LinkEvent
}

/** The screen with the Host's time now at [now] (see [HostClock]): only readings show a time. */
fun Screen.at(now: Instant): Screen = if (this is Screen.Readings) copy(time = now) else this

/**
 * The screen after [event]. Each Snapshot is complete in itself, so a line that is not one
 * is skipped and the screen stays as it was. Fields the app does not know are ignored.
 */
fun Screen.after(event: LinkEvent): Screen =
    when (event) {
        LinkEvent.Connected -> this
        LinkEvent.Lost -> Screen.LinkLost
        is LinkEvent.Line -> read(event.text)?.let { next -> if (this is Screen.Readings) next.withTablet(tabletAlerts, tabletBattery) else next } ?: this
    }

private fun read(line: String): Screen? {
    val snapshot = try {
        Json.parseToJsonElement(line) as? JsonObject
    } catch (_: IllegalArgumentException) {
        null
    } ?: return null
    // Any number is a version, however large or odd; only version 1 is read further.
    val version = snapshot.number("version") ?: return null
    // Compared exactly: a number that only rounds to 1 as a double (1.0000000000000001) is another version.
    if (version.content.toBigDecimalOrNull()?.compareTo(SNAPSHOT_VERSION.toBigDecimal()) != 0) return Screen.UpdateApp(version.content)
    val time = snapshot.text("generated_at")?.let(::instantOrNull) ?: return null
    val system = snapshot["system"] as? JsonObject ?: return null
    val cpu = system["cpu"] as? JsonObject
    val ram = (system["ram"] as? JsonObject)?.let { ram ->
        val total = ram.number("total_bytes")?.longOrNull
        val used = ram.number("used_bytes")?.longOrNull
        val available = ram.number("available_bytes")?.longOrNull
        if (total != null && used != null && available != null) Ram(total, used, available) else null
    }
    val gpu = (system["gpu"] as? JsonObject)?.let { gpu ->
        Gpu(
            loadPercent = gpu.number("load_percent")?.doubleOrNull,
            vramUsedBytes = gpu.number("vram_used_bytes")?.longOrNull,
            vramTotalBytes = gpu.number("vram_total_bytes")?.longOrNull,
            temperatureCelsius = gpu.number("temperature_celsius")?.doubleOrNull,
        )
    }
    val network = (system["network"] as? JsonObject)?.let { network ->
        Network(
            receiveBytesPerSecond = network.number("receive_bytes_per_second")?.doubleOrNull,
            transmitBytesPerSecond = network.number("transmit_bytes_per_second")?.doubleOrNull,
        )
    }
    return Screen.Readings(
        time = time,
        cpuLoadPercent = cpu?.number("load_percent")?.doubleOrNull,
        ram = ram,
        coreLoadPercent = cpu?.numbers("core_load_percent"),
        cpuTemperatureCelsius = cpu?.number("temperature_celsius")?.doubleOrNull,
        gpu = gpu,
        disks = (system["disks"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let(::disk) },
        network = network,
        uptimeSeconds = system.number("uptime_seconds")?.longOrNull,
        utcOffset = snapshot.number("utc_offset_seconds")?.intOrNull?.let { runCatching { ZoneOffset.ofTotalSeconds(it) }.getOrNull() },
        track = (snapshot["track"] as? JsonObject)?.let(::track),
        feed = (snapshot["bar_feed"] as? JsonObject)?.let(::barFeed),
        alerts = (snapshot["alerts"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let(::alert) }.orEmpty(),
        presence = when (snapshot.text("presence")) {
            "idle" -> Presence.IDLE
            "locked" -> Presence.LOCKED
            else -> Presence.ACTIVE
        },
        thresholds = (snapshot["thresholds"] as? JsonObject)?.let(::thresholds) ?: Thresholds(),
        pcBacklight = system.number("backlight_fraction")?.doubleOrNull?.takeIf { it.isFinite() },
        fans = (snapshot["fans"] as? JsonObject)?.let(::fans),
        answer = (snapshot["answer"] as? JsonObject)?.let(::answer),
        sound = (snapshot["sound"] as? JsonObject)?.let(::sound),
    )
}

/**
 * The sound the Host sent; an output without its name, a finite volume or its mute is none, and a
 * volume past 1 shows as 1; a mic without its mute or its recording is none.
 */
private fun sound(sound: JsonObject): Sound {
    val output = (sound["output"] as? JsonObject)?.let { output ->
        val name = output.text("name")?.takeIf { it.isNotBlank() }
        val volume = output.number("volume")?.doubleOrNull?.takeIf { it.isFinite() }
        val muted = output.number("muted")?.booleanOrNull
        if (name == null || volume == null || muted == null) null else Output(name, volume.coerceIn(0.0, 1.0), muted)
    }
    val mic = (sound["mic"] as? JsonObject)?.let { mic ->
        val muted = mic.number("muted")?.booleanOrNull
        val recording = mic.number("recording")?.booleanOrNull
        if (muted == null || recording == null) null else Mic(muted, recording)
    }
    // A camera without both its members is none.
    val camera = (sound["camera"] as? JsonObject)?.let { camera ->
        val on = camera.number("on")?.booleanOrNull
        val inUse = camera.number("in_use")?.booleanOrNull
        if (on == null || inUse == null) null else Camera(on, inUse)
    }
    return Sound(output, mic, camera)
}

/** The fans the Host sent; a mode the app does not know reads as a custom speed. */
private fun fans(fans: JsonObject): Fans =
    Fans(
        mode = when (fans.text("mode")) {
            "auto" -> FanMode.AUTO
            "max" -> FanMode.MAX
            else -> null
        },
        cpuRpm = fans.number("cpu_rpm")?.intOrNull,
        gpuRpm = fans.number("gpu_rpm")?.intOrNull,
    )

/** The Host's answer, or null without its ok. */
private fun answer(answer: JsonObject): Answer? {
    val ok = answer.number("ok")?.booleanOrNull ?: return null
    return Answer(answer.text("id"), ok, answer.text("error"))
}

/** The Host's thresholds; one missing or not a finite number keeps its default. */
private fun thresholds(sent: JsonObject): Thresholds {
    val defaults = Thresholds()
    fun value(key: String, default: Double) = sent.number(key)?.doubleOrNull?.takeIf { it.isFinite() } ?: default
    return Thresholds(
        cpuWarnCelsius = value("cpu_warn_celsius", defaults.cpuWarnCelsius),
        cpuCriticalCelsius = value("cpu_critical_celsius", defaults.cpuCriticalCelsius),
        gpuWarnCelsius = value("gpu_warn_celsius", defaults.gpuWarnCelsius),
        gpuCriticalCelsius = value("gpu_critical_celsius", defaults.gpuCriticalCelsius),
        ramAvailableBelowGib = value("ram_available_below_gb", defaults.ramAvailableBelowGib),
    )
}

/** An alert the Host sent, or null without its text. A tone the app does not know reads as a warning. */
private fun alert(alert: JsonObject): Alert? {
    val text = alert.text("text") ?: return null
    val tone = if (alert.text("tone") == "critical") Tone.CRITICAL else Tone.WARN
    return Alert(tone, text, alert.text("source") ?: text)
}

/** A disk the Host listed, or null when it lacks its mount point or a size. */
private fun disk(disk: JsonObject): Disk? {
    return Disk(
        mountPoint = disk.text("mount_point") ?: return null,
        totalBytes = disk.number("total_bytes")?.longOrNull ?: return null,
        usedBytes = disk.number("used_bytes")?.longOrNull ?: return null,
        availableBytes = disk.number("available_bytes")?.longOrNull ?: return null,
        readBytesPerSecond = disk.number("read_bytes_per_second")?.doubleOrNull,
        writeBytesPerSecond = disk.number("write_bytes_per_second")?.doubleOrNull,
    )
}

/** A list of numbers, or null when the field is missing or any item is not a number. */
private fun JsonObject.numbers(key: String): List<Double>? {
    val items = this[key] as? JsonArray ?: return null
    return items.map { item -> (item as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull ?: return null }
}

internal fun JsonObject.number(key: String): JsonPrimitive? = (this[key] as? JsonPrimitive)?.takeUnless { it.isString }

internal fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun instantOrNull(text: String): Instant? =
    try {
        java.time.OffsetDateTime.parse(text).toInstant()
    } catch (_: DateTimeParseException) {
        null
    }
