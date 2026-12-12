package dev.cptdawn.cockpit

import java.time.Instant
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * The feed versions this app reads: 1, `factory bar`'s; 2, `factory cockpit`'s, which keeps 1's
 * shape; 3, which drops 2's Host section, counts CI's green repos, its jobs and its runners, and
 * adds the Docket; and 4, which drops 3's Leads section and the Docket's agents in progress (see
 * contract/README.md and ADR 0003). CockPit owns the contract; the factory makes the feed.
 */
val FEED_VERSIONS = setOf(1.0, 2.0, 3.0, 4.0)

/** The factory's judgment of a chip or row, in the bar feed's own words. */
enum class Tone { OK, BUSY, WARN, CRITICAL, MUTED }

/**
 * The factory's bar feed as the Host relayed it. [stale] means the runs since it failed. [sources]
 * holds each row's place (its section's and its own) by the name the Host's Alerts give it; a
 * feed read off the Link is named over every row the Host saw, including any the app skips.
 */
data class BarFeed(
    val stale: Boolean,
    val chips: List<Chip>,
    val sections: List<Section>,
    val sources: Map<String, Pair<Int, Int>> = rowSources(sections),
    /** The feed v3's Docket, kept out of [sections]: it has its own panel. Null in a feed without one. */
    val docket: Docket? = null,
)

/**
 * The feed v3's count of the owner's open issues and PRs across their repos: [counts] null when the
 * factory could not read them (its [error] says why) or the app cannot; with an [error] and counts,
 * they are the last known ones, from [staleSince].
 */
data class Docket(val counts: Counts?, val error: String? = null, val staleSince: Instant? = null) {
    data class Counts(val yours: Yours, val agents: Agents, val parked: Int, val repos: List<Repo>)

    /** What waits on the owner, and how much of it opened and closed today. */
    data class Yours(val triage: Int, val build: Int, val review: Int, val openedToday: Int, val closedToday: Int) {
        val total: Int get() = triage + build + review
    }

    /** What is queued for the agents, and how much of it opened and closed today; [inProgress] null from feed v4 on, which counts none. */
    data class Agents(val waiting: Int, val inProgress: Int?, val openedToday: Int, val closedToday: Int) {
        val total: Int get() = waiting + (inProgress ?: 0)
    }

    /** One of the busiest repos, [repo] as owner/name, with its Yours and Agents' counts. */
    data class Repo(val repo: String, val yours: Int, val agents: Int)
}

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
    /** How many repos the feed v3's CI counts green, which it sends no row for; null in any other section or feed. */
    val green: Int? = null,
    /** The feed v3's count of CI's jobs; null in any other section, or in a feed that counts none. */
    val jobs: Jobs? = null,
    /** The feed v3's count of the owner's runners; null in any other section, or when the owner runs none. */
    val runners: Runners? = null,
)

/** CI's jobs in counts: those waiting for a runner, the longest-waiting since [queuedSince] (null when none waits or the feed gives no time), and those running. */
data class Jobs(val queued: Int, val running: Int, val queuedSince: Instant? = null)

/** The owner's runners as slots: [busy] and [idle] out of the [total] there should be; the rest are offline or not there. */
data class Runners(val busy: Int, val idle: Int, val total: Int) {
    /** The slots neither busy nor idle. */
    val away: Int get() = total - busy - idle
}

sealed interface Row {
    val label: String
    val text: String
    val tone: Tone

    /** A usage window: [value] from 0 to 1, resetting at [until] when the factory knows when. */
    data class Meter(override val label: String, val value: Double, override val text: String, override val tone: Tone, val until: Instant?) : Row

    data class Text(override val label: String, override val text: String, override val tone: Tone) : Row

    /** A quiet line the app sets under a section's rows, such as CI's count of its green repos; the feed never sends one. */
    data class Quiet(override val text: String) : Row {
        override val label: String get() = ""
        override val tone: Tone get() = Tone.MUTED
    }
}

/**
 * What a media player on the PC plays, and where it has got to: [positionMs] true at the
 * Snapshot's time (null when the player gives none), [lengthMs] null for a live stream or a player
 * that gives none, [rate] 1 at normal speed, [colours] the glow's opaque ARGB colours, most dominant
 * first: empty when the Host sends none, or none the app can read.
 */
data class Track(
    val title: String,
    val artists: List<String>,
    val album: String?,
    val playing: Boolean,
    val positionMs: Long? = null,
    val lengthMs: Long? = null,
    val rate: Double = 1.0,
    val colours: List<Int> = emptyList(),
)

/**
 * The Snapshot's `bar_feed`, or null without one or when its feed is of a version not in [FEED_VERSIONS]. Chips,
 * sections and rows the app cannot read are skipped; an unknown or missing tone is muted.
 */
internal fun barFeed(barFeed: JsonObject): BarFeed? {
    val stale = (barFeed["stale"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: return null
    val feed = barFeed["feed"] as? JsonObject ?: return null
    val version = feed.number("version")?.doubleOrNull
    if (version !in FEED_VERSIONS) return null
    // Rows are named over every section and row the Host walked, read or not, so a row the app
    // cannot read never shifts the names of those after it.
    val names = SourceNames()
    val sources = HashMap<String, Pair<Int, Int>>()
    val sections = ArrayList<Section>()
    var docket: Docket? = null
    for (raw in feed["sections"] as? JsonArray ?: JsonArray(emptyList())) {
        if (raw is JsonObject && raw.text("id") == "docket") {
            // Feed v3 counts the agents' issues in progress; v4 has none to count.
            docket = docket ?: readDocket(raw, countsInProgress = version == 3.0)
            continue
        }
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
        docket = docket,
    )
}

private fun readDocket(docket: JsonObject, countsInProgress: Boolean): Docket {
    fun JsonObject.group(key: String): JsonObject? = this[key] as? JsonObject
    val counts = run {
        val yours = docket.group("yours") ?: return@run null
        val agents = docket.group("agents") ?: return@run null
        Docket.Counts(
            yours = Docket.Yours(
                triage = yours.count("triage") ?: return@run null,
                build = yours.count("build") ?: return@run null,
                review = yours.count("review") ?: return@run null,
                openedToday = yours.count("opened_today") ?: return@run null,
                closedToday = yours.count("closed_today") ?: return@run null,
            ),
            agents = Docket.Agents(
                waiting = agents.count("waiting") ?: return@run null,
                inProgress = if (countsInProgress) agents.count("in_progress") ?: return@run null else null,
                openedToday = agents.count("opened_today") ?: return@run null,
                closedToday = agents.count("closed_today") ?: return@run null,
            ),
            parked = docket.count("parked") ?: return@run null,
            repos = docket.objects("repos").mapNotNull { repo ->
                Docket.Repo(repo.text("repo") ?: return@mapNotNull null, repo.count("yours") ?: return@mapNotNull null, repo.count("agents") ?: return@mapNotNull null)
            },
        )
    }
    return Docket(counts, error = docket.text("error"), staleSince = docket.text("stale_since")?.let(::instantOrNull))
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
        colours = colours(track["colours"]),
    )
}

/** A track's two or three `#rrggbb` colours as opaque ARGB; none when any is not one. */
private fun colours(colours: Any?): List<Int> {
    val list = colours as? JsonArray ?: return emptyList()
    if (list.size !in 2..3) return emptyList()
    return list.map { item ->
        val text = (item as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return emptyList()
        if (!COLOUR.matches(text)) return emptyList()
        (0xFF shl 24) or text.substring(1).toInt(16)
    }
}

private val COLOUR = Regex("#[0-9a-fA-F]{6}")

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
        green = section.count("green"),
        jobs = (section["jobs"] as? JsonObject)?.let(::jobs),
        runners = (section["runners"] as? JsonObject)?.let(::runners),
    )
}

/** CI's jobs, or null when a count is missing or no count; a time it cannot read, or one with nothing queued, is left out. */
private fun jobs(jobs: JsonObject): Jobs? {
    val queued = jobs.count("queued") ?: return null
    return Jobs(queued, jobs.count("running") ?: return null, jobs.text("queued_since")?.let(::instantOrNull).takeIf { queued > 0 })
}

/** The owner's runners, or null when a count is missing, no count, or there is no slot; more busy and idle ones than the total make the total. */
private fun runners(runners: JsonObject): Runners? {
    val busy = runners.count("busy") ?: return null
    val idle = runners.count("idle") ?: return null
    val total = runners.count("total")?.takeIf { it > 0 } ?: return null
    return Runners(busy, idle, maxOf(total, busy + idle))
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

/** A whole count at [key]: null when it is missing, below 0, fractional or past what an Int holds. */
private fun JsonObject.count(key: String): Int? = number(key)?.doubleOrNull?.takeIf { it >= 0 && it <= Int.MAX_VALUE && it == Math.floor(it) }?.toInt()

private fun JsonObject.objects(key: String): List<JsonObject> = (this[key] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
