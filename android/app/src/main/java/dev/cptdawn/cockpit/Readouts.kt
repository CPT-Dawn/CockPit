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

/** A duration as hours and minutes, the one form every duration on the CockPit takes: `62h 14m`, hours past a day. */
private fun hoursMinutes(minutes: Long): String = "%dh %02dm".format(Locale.ROOT, minutes / 60, minutes % 60)

/** How long the PC has been up, in whole minutes: `74h 12m`. */
fun uptime(seconds: Long): String = hoursMinutes(seconds / 60)

/**
 * How long until a usage window resets, as hours and minutes rounded up, so the last minute reads
 * `0h 01m` and the reset shows "now". It changes once a minute, however far away the reset is.
 */
fun countdown(until: Instant, now: Instant): String {
    val left = Duration.between(now, until)
    if (left.isNegative || left.isZero) return "now"
    val wholeMinutes = left.toMinutes()
    return hoursMinutes(if (left == Duration.ofMinutes(wholeMinutes)) wholeMinutes else wholeMinutes + 1)
}

/** The longest wait the CockPit writes, in minutes: `9999h 59m`, so a wait always fits its place. */
private const val LONGEST_WAIT_MINUTES = 9999L * 60 + 59

/**
 * How long something has waited [since], as hours and minutes rounded down: `1h 23m`, `0h 00m` in
 * its first minute or when [since] is still ahead, and never more than `9999h 59m`. It changes once a minute.
 */
fun waited(since: Instant, now: Instant): String = hoursMinutes(Duration.between(since, now).toMinutes().coerceIn(0, LONGEST_WAIT_MINUTES))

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
