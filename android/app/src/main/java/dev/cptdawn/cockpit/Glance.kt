package dev.cptdawn.cockpit

import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val clock = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
private val date = DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", Locale.ENGLISH)

/** The time on the CockPit's clock, hours and minutes, in the PC's zone, or in [fallback] when the Host sent none. */
fun clockText(readings: Screen.Readings, fallback: ZoneId): String = clock.format(readings.time.atZone(readings.utcOffset ?: fallback))

fun dateText(readings: Screen.Readings, fallback: ZoneId): String = date.format(readings.time.atZone(readings.utcOffset ?: fallback))
