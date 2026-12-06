package dev.cptdawn.cockpit

import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket

/** The port the app connects to on the tablet; `adb reverse` carries it to the Host. */
const val TABLET_PORT = 47800

/** How long to wait before the next try: [firstMillis], doubling each time, at most [maxMillis]. */
class Backoff(private val firstMillis: Long = 250, private val maxMillis: Long = 5_000) {
    fun delayMillis(attempt: Int): Long {
        var delay = firstMillis
        repeat(attempt) {
            if (delay >= maxMillis) return maxMillis
            delay *= 2
        }
        return delay.coerceAtMost(maxMillis)
    }
}

/**
 * The app's link to the Host: it connects to [host]:[port], reports each line it reads, and
 * after a lost link tries again with [backoff] until [stop]. [onEvent] runs on the link's
 * own thread. A link can be started again after it stops.
 */
class Link(
    private val host: String = "127.0.0.1",
    private val port: Int = TABLET_PORT,
    private val backoff: Backoff = Backoff(),
    private val onEvent: (LinkEvent) -> Unit,
) {
    private val lock = Object()
    private var thread: Thread? = null
    private var socket: Socket? = null

    @Volatile
    private var running = false

    fun start() {
        synchronized(lock) {
            if (thread != null) return
            running = true
            thread = Thread(::run, "cockpit-link").apply {
                isDaemon = true
                start()
            }
        }
    }

    /** Stops the link and waits for its thread; no event is reported after it returns. */
    fun stop() {
        val stopping = synchronized(lock) {
            running = false
            closeQuietly(socket)
            thread.also { thread = null }
        } ?: return
        stopping.interrupt()
        stopping.join(CONNECT_TIMEOUT_MS)
    }

    private fun run() {
        var attempt = 0
        while (running) {
            val socket = Socket()
            synchronized(lock) {
                if (!running) return
                this.socket = socket
            }
            var connected = false
            try {
                socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS.toInt())
                connected = true
                attempt = 0
                report(LinkEvent.Connected)
                socket.getInputStream().bufferedReader(Charsets.UTF_8).forEachLine { report(LinkEvent.Line(it)) }
            } catch (_: IOException) {
                // A refused connect or a broken link: both end in a retry below.
            } finally {
                closeQuietly(socket)
            }
            if (connected) report(LinkEvent.Lost)
            try {
                Thread.sleep(backoff.delayMillis(attempt++))
            } catch (_: InterruptedException) {
                return
            }
        }
    }

    private fun report(event: LinkEvent) {
        synchronized(lock) {
            if (running) onEvent(event)
        }
    }

    private fun closeQuietly(socket: Socket?) {
        try {
            socket?.close()
        } catch (_: IOException) {
        }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 2_000L
    }
}
