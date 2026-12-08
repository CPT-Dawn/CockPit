package dev.cptdawn.cockpit

import dev.cptdawn.cockpit.panel.ORBIT_SECONDS
import dev.cptdawn.cockpit.panel.PAGE_SECONDS
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * The Host's time on the tablet. The tablet's own clock cannot be trusted (it may never have been
 * set), so the time runs from the last Snapshot's time, kept going on a monotonic clock such as
 * `SystemClock.elapsedRealtime`.
 */
class HostClock {
    private var hostTime: Instant? = null
    private var monotonicAt = 0L

    /** A Snapshot generated at [hostTime] arrived at [monotonicMillis]. A time heard before changes nothing. */
    fun heard(hostTime: Instant, monotonicMillis: Long) {
        if (hostTime == this.hostTime) return
        this.hostTime = hostTime
        monotonicAt = monotonicMillis
    }

    /** The Host's time at [monotonicMillis], or null before any Snapshot. */
    fun now(monotonicMillis: Long): Instant? = hostTime?.plusMillis(monotonicMillis - monotonicAt)
}

/**
 * The milliseconds from [now] on the Host's clock until something shown next changes between
 * Snapshots: the clock's minute where [offset] puts it, the next page turn or orbit step, or a countdown to one of
 * [resets] rolling over its own minute or reaching its reset. Nothing on the screen changes on a plain second.
 */
fun untilNextTick(now: Instant, offset: ZoneOffset, resets: List<Instant>): Long {
    val ms = now.toEpochMilli()
    var next = minOf(
        MINUTE_MS - Math.floorMod(ms + offset.totalSeconds * 1_000L, MINUTE_MS),
        PAGE_SECONDS * 1_000L - Math.floorMod(ms, PAGE_SECONDS * 1_000L),
        ORBIT_SECONDS * 1_000L - Math.floorMod(ms, ORBIT_SECONDS * 1_000L),
    )
    for (reset in resets) {
        val left = reset.toEpochMilli() - ms
        // A countdown rounds up, so it changes as the time left reaches each whole minute, and zero.
        if (left > 0) next = minOf(next, Math.floorMod(left, MINUTE_MS).takeIf { it > 0 } ?: MINUTE_MS)
    }
    return next
}

/** As above for these readings: the PC's offset, or [fallback]'s at [now] when the Host sent none, and the feed's reset times. */
fun Screen.Readings.untilNextTick(now: Instant, fallback: ZoneId): Long {
    val resets = feed?.sections.orEmpty().flatMap { section -> section.rows.mapNotNull { (it as? Row.Meter)?.until } }
    return untilNextTick(now, utcOffset ?: fallback.rules.getOffset(now), resets)
}

private const val MINUTE_MS = 60_000L

/**
 * Keeps one wake pending for the screen, at the next change of what it shows (see [untilNextTick]).
 * Each tick and each new screen plans it again, so a Snapshot that brings a new offset or reset time
 * moves the pending wake rather than leaving it where the old readings put it.
 */
class Wakes(private val post: (delayMs: Long) -> Unit, private val cancel: () -> Unit, private val zone: () -> ZoneId) {
    /**
     * [screen] shows now, at the Host's time [now] (null before any Snapshot): drops the pending wake
     * and plans the next, at the next change of the time the screen shows or of [now], whichever comes first.
     */
    fun plan(screen: Screen, now: Instant?) {
        cancel()
        val readings = screen as? Screen.Readings
        // Before readings and the Host's time, nothing shown keeps time: look again in a second.
        if (now == null || readings == null) return post(1_000L)
        // A Snapshot shows the time it was generated, a little before now. The next change of what it
        // shows may have come already (its minute ended on the way): then the wake comes at once.
        val shown = readings.time
        val due = shown.toEpochMilli() + readings.untilNextTick(shown, zone()) - now.toEpochMilli()
        post(minOf(due, readings.untilNextTick(now, zone())).coerceAtLeast(0L))
    }
}
