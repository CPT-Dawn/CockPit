package dev.cptdawn.cockpit

import java.time.Instant
import java.time.format.DateTimeParseException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/** The Snapshot version this app reads; see contract/snapshot.v1.schema.json. */
const val SNAPSHOT_VERSION = 1L

/** What the CockPit shows. The link and its Snapshots decide it through [after]. */
sealed interface Screen {
    /** No link to the Host, or none yet: the screen stays black. */
    data object LinkLost : Screen

    /** The latest v1 Snapshot. A reading the Host left out is null. */
    data class Readings(val time: Instant, val cpuLoadPercent: Double?, val ram: Ram?) : Screen

    /** The Host speaks a Snapshot version this app does not know, written as it came. */
    data class UpdateApp(val version: String) : Screen
}

data class Ram(val totalBytes: Long, val usedBytes: Long, val availableBytes: Long)

/** What happens on the link to the Host. */
sealed interface LinkEvent {
    data object Connected : LinkEvent

    /** One line of the Host's stream, which should hold one Snapshot. */
    data class Line(val text: String) : LinkEvent

    data object Lost : LinkEvent
}

/**
 * The screen after [event]. Each Snapshot is complete in itself, so a line that is not one
 * is skipped and the screen stays as it was. Fields the app does not know are ignored.
 */
fun Screen.after(event: LinkEvent): Screen =
    when (event) {
        LinkEvent.Connected -> this
        LinkEvent.Lost -> Screen.LinkLost
        is LinkEvent.Line -> read(event.text) ?: this
    }

private fun read(line: String): Screen? {
    val snapshot = try {
        Json.parseToJsonElement(line) as? JsonObject
    } catch (_: IllegalArgumentException) {
        null
    } ?: return null
    // Any number is a version, however large or odd; only version 1 is read further.
    val version = snapshot.number("version") ?: return null
    if (version.doubleOrNull != SNAPSHOT_VERSION.toDouble()) return Screen.UpdateApp(version.content)
    val time = snapshot.text("generated_at")?.let(::instantOrNull) ?: return null
    val system = snapshot["system"] as? JsonObject ?: return null
    val cpu = system["cpu"] as? JsonObject
    val ram = (system["ram"] as? JsonObject)?.let { ram ->
        val total = ram.number("total_bytes")?.longOrNull
        val used = ram.number("used_bytes")?.longOrNull
        val available = ram.number("available_bytes")?.longOrNull
        if (total != null && used != null && available != null) Ram(total, used, available) else null
    }
    return Screen.Readings(time, cpu?.number("load_percent")?.doubleOrNull, ram)
}

private fun JsonObject.number(key: String): JsonPrimitive? = (this[key] as? JsonPrimitive)?.takeUnless { it.isString }

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun instantOrNull(text: String): Instant? =
    try {
        java.time.OffsetDateTime.parse(text).toInstant()
    } catch (_: DateTimeParseException) {
        null
    }
