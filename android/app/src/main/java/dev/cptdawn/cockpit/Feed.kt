package dev.cptdawn.cockpit

import java.time.Instant
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * The feed versions this app reads: 1, `factory bar`'s, and 2, `factory cockpit`'s, which keeps 1's
 * shape (see contract/README.md). The factory owns the feed.
 */
val FEED_VERSIONS = setOf(1.0, 2.0)

/** The factory's judgment of a chip or row, in the bar feed's own words. */
enum class Tone { OK, BUSY, WARN, CRITICAL, MUTED }

/**
 * The factory's bar feed as the Host relayed it. [stale] means the runs since it failed. [sources]
 * holds each row's place (its section's and its own) by the name the Host's Alerts give it; a
 * feed read off the Link is named over every row the Host saw, including any the app skips.
 */
data class BarFeed(val stale: Boolean, val chips: List<Chip>, val sections: List<Section>, val sources: Map<String, Pair<Int, Int>> = rowSources(sections))

/**
 * Names feed items as the Host names their Alert sources: `<kind>:<part>:<part>`, each part with `%`
 * and `:` escaped, and an item sharing its name with an earlier one gets `:2`, `:3` after it,
 * counted over every item of the kind (see the contract's README).
 */
private class SourceNames {
    private val seen = HashMap<String, Int>()

    fun name(kind: String, vararg parts: String): String {
        val name = kind + parts.joinToString("") { ":" + it.replace("%", "%25").replace(":", "%3A") }
        val count = seen.merge(name, 1, Int::plus)!!
        return if (count > 1) "$name:$count" else name
    }
}

/** The Host's names for [sections]' rows, as it would give them had it sent just these. */
fun rowSources(sections: List<Section>): Map<String, Pair<Int, Int>> {
    val names = SourceNames()
    val sources = HashMap<String, Pair<Int, Int>>()
    sections.forEachIndexed { s, section -> section.rows.forEachIndexed { r, row -> sources[names.name("feed", section.id, row.label)] = s to r } }
    return sources
}

/** One glance chip. Its [label] is a Nerd Font glyph. */
data class Chip(val id: String, val label: String, val text: String, val tone: Tone)

data class Section(
    val title: String,
    val rows: List<Row>,
    val note: String? = null,
    val error: String? = null,
    /** When the section's numbers went old. */
    val staleSince: Instant? = null,
    /** What the factory calls the section, which Alert sources name it by. */
    val id: String = title.lowercase(Locale.ROOT),
)

sealed interface Row {
    val label: String
    val text: String
    val tone: Tone

    /** A usage window: [value] from 0 to 1, resetting at [until] when the factory knows when. */
    data class Meter(override val label: String, val value: Double, override val text: String, override val tone: Tone, val until: Instant?) : Row

    data class Text(override val label: String, override val text: String, override val tone: Tone) : Row
}

/**
 * What a media player on the PC plays, and where it has got to: [positionMs] true at the
 * Snapshot's time (null when the player gives none), [lengthMs] null for a live stream or a player
 * that gives none, [rate] 1 at normal speed.
 */
data class Track(
    val title: String,
    val artists: List<String>,
    val album: String?,
    val playing: Boolean,
    val positionMs: Long? = null,
    val lengthMs: Long? = null,
    val rate: Double = 1.0,
)

/**
 * The Snapshot's `bar_feed`, or null without one or when its feed is of a version not in [FEED_VERSIONS]. Chips,
 * sections and rows the app cannot read are skipped; an unknown or missing tone is muted.
 */
internal fun barFeed(barFeed: JsonObject): BarFeed? {
    val stale = (barFeed["stale"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: return null
    val feed = barFeed["feed"] as? JsonObject ?: return null
    if (feed.number("version")?.doubleOrNull !in FEED_VERSIONS) return null
    // Rows are named over every section and row the Host walked, read or not, so a row the app
    // cannot read never shifts the names of those after it.
    val names = SourceNames()
    val sources = HashMap<String, Pair<Int, Int>>()
    val sections = ArrayList<Section>()
    for (raw in feed["sections"] as? JsonArray ?: JsonArray(emptyList())) {
        val read = (raw as? JsonObject)?.let(::section)
        var kept = 0
        for (rawRow in (raw as? JsonObject)?.get("rows") as? JsonArray ?: JsonArray(emptyList())) {
            val name = names.name("feed", (raw as? JsonObject)?.text("id").orEmpty(), (rawRow as? JsonObject)?.text("label").orEmpty())
            if (read != null && (rawRow as? JsonObject)?.let(::row) != null) sources[name] = sections.size to kept++
        }
        if (read != null) sections += read
    }
    return BarFeed(
        stale = stale,
        chips = feed.objects("glance").mapNotNull(::chip),
        sections = sections,
        sources = sources,
    )
}

internal fun track(track: JsonObject): Track? {
    return Track(
        title = track.text("title") ?: return null,
        artists = (track["artists"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }.orEmpty(),
        album = track.text("album"),
        playing = (track["playing"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: return null,
        positionMs = track.number("position_ms")?.doubleOrNull?.takeIf { it >= 0 && it.isFinite() }?.toLong(),
        lengthMs = track.number("length_ms")?.doubleOrNull?.takeIf { it > 0 && it.isFinite() }?.toLong(),
        rate = track.number("rate")?.doubleOrNull?.takeIf { it.isFinite() } ?: 1.0,
    )
}

private fun chip(chip: JsonObject): Chip? {
    return Chip(
        id = chip.text("id") ?: return null,
        label = chip.text("label") ?: return null,
        text = chip.text("text") ?: return null,
        tone = tone(chip),
    )
}

private fun section(section: JsonObject): Section? {
    val title = section.text("title") ?: return null
    return Section(
        title = title,
        rows = section.objects("rows").mapNotNull(::row),
        note = section.text("note"),
        error = section.text("error"),
        staleSince = section.text("stale_since")?.let(::instantOrNull),
        id = section.text("id") ?: title.lowercase(Locale.ROOT),
    )
}

private fun row(row: JsonObject): Row? {
    val label = row.text("label") ?: return null
    val text = row.text("text") ?: return null
    return when (row.text("kind")) {
        "meter" -> Row.Meter(label, row.number("value")?.doubleOrNull ?: return null, text, tone(row), row.text("until")?.let(::instantOrNull))
        "text" -> Row.Text(label, text, tone(row))
        else -> null
    }
}

private fun tone(item: JsonObject): Tone =
    when (item.text("tone")) {
        "ok" -> Tone.OK
        "busy" -> Tone.BUSY
        "warn" -> Tone.WARN
        "critical" -> Tone.CRITICAL
        else -> Tone.MUTED
    }

private fun JsonObject.objects(key: String): List<JsonObject> = (this[key] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
