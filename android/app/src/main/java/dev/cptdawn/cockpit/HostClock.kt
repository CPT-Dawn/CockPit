package dev.cptdawn.cockpit

import dev.cptdawn.cockpit.panel.PAGE_SECONDS
import java.time.Instant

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
 * The milliseconds from [now] on the Host's clock until the screen next changes between Snapshots:
 * the next minute (the clock and the countdowns) or the next page turn, whichever comes first.
 * Nothing on the screen changes on a plain second.
 */
fun untilNextTick(now: Instant): Long {
    val ms = now.toEpochMilli()
    return minOf(60_000L - Math.floorMod(ms, 60_000L), PAGE_SECONDS * 1_000L - Math.floorMod(ms, PAGE_SECONDS * 1_000L))
}
