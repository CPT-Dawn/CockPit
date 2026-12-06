package dev.cptdawn.cockpit

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

private val clock = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)
private val date = DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", Locale.ENGLISH)
private val hourMinute = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

/** The time on the CockPit's clock, in the PC's zone, or in [fallback] when the Host sent none. */
fun clockText(readings: Screen.Readings, fallback: ZoneId): String = clock.format(readings.time.atZone(readings.utcOffset ?: fallback))

fun dateText(readings: Screen.Readings, fallback: ZoneId): String = date.format(readings.time.atZone(readings.utcOffset ?: fallback))

fun trackText(track: Track): String =
    (listOf((if (track.playing) "Playing " else "Paused ") + track.title) + listOfNotNull(track.artists.joinToString(", ").ifEmpty { null }, track.album))
        .joinToString(" · ")

/** One line of the bar feed as the plain view writes it. */
data class Shown(val text: String, val tone: Tone, val kind: Kind) {
    enum class Kind { CHIP, TITLE, ROW }
}

/**
 * The bar feed at [now], as the plain view writes it: every chip, then each section's title and
 * rows, a usage window's reset counting down to [now]. Times read in [zone].
 */
fun glance(feed: BarFeed, now: Instant, zone: ZoneId = ZoneOffset.UTC): List<Shown> = buildList {
    if (feed.stale) add(Shown("Factory feed is stale", Tone.WARN, Shown.Kind.TITLE))
    feed.chips.forEach { add(Shown("${it.id} ${it.text}", it.tone, Shown.Kind.CHIP)) }
    feed.sections.forEach { section ->
        val title = listOfNotNull(section.title, section.note, section.error, section.staleSince?.let { "stale since " + hourMinute.format(it.atZone(zone)) })
        add(Shown(title.joinToString(" · "), if (section.error != null || section.staleSince != null) Tone.WARN else Tone.MUTED, Shown.Kind.TITLE))
        section.rows.forEach { row ->
            val reset = (row as? Row.Meter)?.until?.let { " · " + countdown(it, now) } ?: ""
            add(Shown("${row.label} ${row.text}$reset", row.tone, Shown.Kind.ROW))
        }
    }
}

/** How long until [until], ticking once a second in the last hour. */
private fun countdown(until: Instant, now: Instant): String {
    val left = Duration.between(now, until)
    if (left.isNegative || left.isZero) return "resetting"
    val s = left.seconds
    return "resets in " + when {
        s < 3_600 -> "${s / 60} min ${s % 60} s"
        s < 86_400 -> "${s / 3_600} h ${s % 3_600 / 60} min"
        else -> "${s / 86_400} d ${s % 86_400 / 3_600} h"
    }
}
