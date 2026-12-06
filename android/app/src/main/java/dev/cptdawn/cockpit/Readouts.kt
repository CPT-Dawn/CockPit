package dev.cptdawn.cockpit

import java.time.Duration
import java.time.Instant
import java.util.Locale

/** A number as the panel writes it, with its unit apart so the unit can be set smaller. */
data class Readout(val number: String, val unit: String)

/** Bytes a second in decimal units, as network and disk speeds are usually given; "--" when unknown. */
fun rate(bytesPerSecond: Double?): Readout {
    val b = bytesPerSecond ?: return Readout("--", "B/s")
    return when {
        b < 1_000 -> Readout("%.0f".format(Locale.ROOT, b), "B/s")
        b < 10_000 -> Readout("%.1f".format(Locale.ROOT, b / 1e3), "kB/s")
        b < 1_000_000 -> Readout("%.0f".format(Locale.ROOT, b / 1e3), "kB/s")
        b < 100_000_000 -> Readout("%.1f".format(Locale.ROOT, b / 1e6), "MB/s")
        b < 1_000_000_000 -> Readout("%.0f".format(Locale.ROOT, b / 1e6), "MB/s")
        else -> Readout("%.2f".format(Locale.ROOT, b / 1e9), "GB/s")
    }
}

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

/** How long until a usage window resets, short enough for a feed row; it ticks each second in the last hour. */
fun countdown(until: Instant, now: Instant): String {
    val left = Duration.between(now, until)
    if (left.isNegative || left.isZero) return "now"
    val s = left.seconds
    return when {
        s < 3_600 -> "%dm %02ds".format(Locale.ROOT, s / 60, s % 60)
        s < 86_400 -> "${s / 3_600}h ${s % 3_600 / 60}m"
        else -> "${s / 86_400}d ${s % 86_400 / 3_600}h"
    }
}
