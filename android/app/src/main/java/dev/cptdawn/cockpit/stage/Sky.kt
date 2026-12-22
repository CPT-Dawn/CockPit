package dev.cptdawn.cockpit.stage

import dev.cptdawn.cockpit.Docket
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin

/** Where the sun stands over Standby's horizon: [x] across the screen, [height] over the horizon's edge in design pixels, and how far the [day] has come, 0 to 1. */
data class Sun(val x: Float, val height: Float, val day: Float)

/** The hours the sun crosses the horizon at, all year: the sky tells the time of day, not the season. */
private const val SUNRISE = 6f
private const val SUNSET = 18.5f

/** How long before the sunrise and after the sunset the horizon still glows, in hours. */
private const val TWILIGHT = 1.4f

/** How high the sun climbs at noon, in design pixels: it grazes the horizon, clear of the clock. */
private const val NOON = 16f

/** How far under the horizon the sun is at midnight. */
private const val MIDNIGHT = -90f

/** The sun at [hour] of the day, 0 to 24: it rises at the left, crosses the horizon by evening and passes under it at night. */
fun sun(hour: Float): Sun {
    val h = ((hour % 24f) + 24f) % 24f
    val along = (h - SUNRISE) / (SUNSET - SUNRISE)
    if (along in 0f..1f) return Sun(120f + 1040f * along, NOON * sin(PI * along).toFloat(), 1f)
    // The night: hours past the sunset, or left before the sunrise, whichever is nearer.
    val after = ((h - SUNSET) + 24f) % 24f
    val before = ((SUNRISE - h) + 24f) % 24f
    val night = after + before
    val day = (1f - minOf(after, before) / TWILIGHT).coerceIn(0f, 1f)
    // It goes under where it set and comes back round to where it will rise.
    return Sun(1160f - 1040f * after / night, MIDNIGHT * sin(PI * after / night).toFloat(), day * day * (3 - 2 * day))
}

/** How warm the full view's sky is at [hour]: 1 at sunrise and sunset, 0 an hour and a half away from either. */
fun warmth(hour: Float): Float {
    val from = minOf(apart(hour, SUNRISE), apart(hour, SUNSET))
    val near = (1f - from / 1.5f).coerceIn(0f, 1f)
    return near * near * (3 - 2 * near)
}

/** The hours between two times of day, the short way round. */
private fun apart(a: Float, b: Float): Float = abs(a - b).let { minOf(it, 24f - it) }

/** How full a stream runs at [bytesPerSecond], 0 to 1: nothing at a kilobyte a second, full at a hundred megabytes, a step for each tenfold. */
fun flow(bytesPerSecond: Float): Float = if (bytesPerSecond <= 1_000f) 0f else ((log10(bytesPerSecond) - 3f) / 5f).coerceIn(0f, 1f)

/** A song's seed, 0 to 1, from its [title] and [artists]: the same song always gets the same world. */
fun seedOf(title: String, artists: List<String>): Float {
    var hash = 17
    for (c in title + "\u0000" + artists.joinToString("\u0000")) hash = hash * 31 + c.code
    // Mixed, so two titles a letter apart are worlds apart.
    hash = hash xor (hash ushr 15)
    hash *= -2048144789
    hash = hash xor (hash ushr 13)
    return (hash ushr 8) / 16_777_216f
}

/** How many issues and pull requests closed between two Snapshots, each side's: what the shooting stars are for. */
data class Closed(val yours: Int, val agents: Int)

/**
 * Watches the Docket's counts of what closed today. The first counts are where it starts from, and a
 * new day's smaller ones start it again, so only something that has just closed counts.
 */
class Closings {
    private var yours = -1
    private var agents = -1

    fun heard(counts: Docket.Counts?): Closed {
        if (counts == null) return Closed(0, 0)
        val now = Closed(rise(yours, counts.yours.closedToday), rise(agents, counts.agents.closedToday))
        yours = counts.yours.closedToday
        agents = counts.agents.closedToday
        return now
    }

    private fun rise(before: Int, now: Int) = if (before < 0) 0 else (now - before).coerceIn(0, MOST)

    private companion object {
        /** A shower at most this long. */
        const val MOST = 4
    }
}
