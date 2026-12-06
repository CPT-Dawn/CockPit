package dev.cptdawn.cockpit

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
