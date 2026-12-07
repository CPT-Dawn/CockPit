package dev.cptdawn.cockpit

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Duration
import java.time.Instant
import java.util.Locale

/** A number as the panel writes it, with its unit apart so the unit can be set smaller. */
data class Readout(val number: String, val unit: String)

/** Bytes a second in decimal units, as network and disk speeds are usually given; "--" when unknown. */
fun rate(bytesPerSecond: Double?): Readout {
    val b = bytesPerSecond?.takeUnless { it.isNaN() } ?: return Readout("--", "B/s")
    if (b < 999.5) return Readout("%.0f".format(Locale.ROOT, b), "B/s")
    // The number never takes more than four characters, so a readout sized for "00.0" holds any rate.
    var v = b / 1e3
    for ((i, unit) in RATE_UNITS.withIndex()) {
        val decimals = when {
            i >= 2 && v < 9.995 -> 2
            v < (if (i == 0) 9.95 else 99.95) -> 1
            else -> 0
        }
        if (v < 999.5) return Readout("%.${decimals}f".format(Locale.ROOT, v), unit)
        v /= 1e3
    }
    return Readout(">999", RATE_UNITS.last())
}

private val RATE_UNITS = listOf("kB/s", "MB/s", "GB/s", "TB/s", "PB/s", "EB/s")

private const val GIB = 1_073_741_824.0

/** Bytes in GiB with one decimal. */
fun gib(bytes: Long): String = "%.1f".format(Locale.ROOT, bytes / GIB)

/** A temperature in whole degrees, "--" when unknown. */
fun celsius(value: Double?): String = value?.let { "%.0f".format(Locale.ROOT, it) } ?: "--"

/** How long the PC has been up: hours and minutes, or days and hours past a day. */
fun uptime(seconds: Long): String {
    val days = seconds / 86_400
    val hours = seconds % 86_400 / 3_600
    val minutes = seconds % 3_600 / 60
    return if (days > 0) "$days d $hours h" else "$hours h $minutes min"
}

/**
 * How long until a usage window resets, short enough for a feed row. It always ends in seconds, so it
 * ticks each second however far away the reset is, as the contract says the app counts down.
 */
fun countdown(until: Instant, now: Instant): String {
    val left = Duration.between(now, until)
    if (left.isNegative || left.isZero) return "now"
    val s = left.seconds
    val ms = "%02dm %02ds".format(Locale.ROOT, s % 3_600 / 60, s % 60)
    return when {
        s < 3_600 -> "%dm %02ds".format(Locale.ROOT, s / 60, s % 60)
        s < 86_400 -> "${s / 3_600}h $ms"
        else -> "${s / 86_400}d %02dh $ms".format(Locale.ROOT, s % 86_400 / 3_600)
    }
}

/**
 * A quantity in a text, with its sign if it has one: a number that stands on its own (no letter,
 * digit, `#`, `.`, `_`, `/` or sign right before it) and is measured in percent or bytes. Any other
 * number may be an identifier (an issue's `#1198`, a ticket's `t12`, a version), so it never counts.
 */
private val QUANTITY = Regex("""(?<![\p{L}\p{N}#._/+-])[-+]?\d+(?:\.\d+)?(?= ?(?:%|[kKMGTP]i?B\b|B\b))""")

/**
 * [to] as it reads [progress] of the way (0 to 1) from [from], each of its quantities (sign and all)
 * counting from the old text's, with the new text's decimals. Only quantities count: texts that differ in
 * more than their quantities, an identifier or a bare number among them, read [to] at once. Any text counts
 * alike, so the feed stays generic.
 */
fun countText(from: String, to: String, progress: Float): String {
    if (progress >= 1f || from == to) return to
    val old = QUANTITY.findAll(from).toList()
    val new = QUANTITY.findAll(to).toList()
    if (old.size != new.size || QUANTITY.replace(from, "#") != QUANTITY.replace(to, "#")) return to
    val p = progress.coerceAtLeast(0f).toDouble()
    val out = StringBuilder()
    var last = 0
    for ((a, b) in old.zip(new)) {
        out.append(to, last, b.range.first)
        val decimals = b.value.substringAfter('.', "").length
        val v = a.value.toDouble() + (b.value.toDouble() - a.value.toDouble()) * p
        // A number past a double's range cannot count.
        if (!v.isFinite()) return to
        val number = BigDecimal(v).setScale(decimals, RoundingMode.HALF_UP).toPlainString()
        // The new text's plus sign stays while its number is positive.
        out.append(if (b.value.startsWith('+') && !number.startsWith('-')) "+$number" else number)
        last = b.range.last + 1
    }
    return out.append(to, last, to.length).toString()
}
