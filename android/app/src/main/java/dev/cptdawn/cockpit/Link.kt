package dev.cptdawn.cockpit

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue

/** The port the app listens on, on the tablet's loopback; the Host dials it through adb. */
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
 * The app's end of the Host's link: it listens on [port] on the tablet's loopback, where the
 * Host dials in through adb, and reports each line the Host sends. The Host keeps one link and
 * dials again only once it has lost the last, so a newer link replaces the one before without
 * the screen going black. While the port is taken it tries again with [backoff] until [stop].
 * [onEvent] runs on the link's own threads, one event at a time. A link can be started again
 * after it stops. [send] writes lines back up the current link (ADR 0002), on a thread of its own.
 */
class Link(
    private val port: Int = TABLET_PORT,
    private val backoff: Backoff = Backoff(),
    private val onEvent: (LinkEvent) -> Unit,
) {
    private val lock = Object()
    private var thread: Thread? = null
    private var server: ServerSocket? = null

    /** The link being read: only its reader reports. */
    private var current: Socket? = null

    /** The writer's queue: each line with the link it was sent on. */
    private val outbox = LinkedBlockingQueue<Pair<Socket, String>>()
    private var writer: Thread? = null

    @Volatile
    private var running = false

    fun start() {
        synchronized(lock) {
            if (thread != null) return
            running = true
            thread = Thread(::listen, "cockpit-link").apply {
                isDaemon = true
                start()
            }
            writer = Thread(::write, "cockpit-link-writer").apply {
                isDaemon = true
                start()
            }
        }
    }

    /**
     * Writes [line] and a newline up the current link, without waiting on the network; false when
     * there is no link. A line still queued when its link is replaced or lost is dropped, never
     * written to the next.
     */
    fun send(line: String): Boolean {
        val socket = synchronized(lock) { current.takeIf { running } } ?: return false
        outbox.put(socket to line)
        return true
    }

    private fun write() {
        while (true) {
            val (socket, line) = try {
                outbox.take()
            } catch (_: InterruptedException) {
                return
            }
            if (synchronized(lock) { current !== socket }) continue
            try {
                socket.getOutputStream().apply {
                    write("$line\n".toByteArray(Charsets.UTF_8))
                    flush()
                }
            } catch (_: IOException) {
                // A broken link: its reader reports it lost.
                closeQuietly(socket)
            }
        }
    }

    /** Stops listening, closes the link and waits for the listener; no event is reported after it returns. */
    fun stop() {
        val stopping = synchronized(lock) {
            running = false
            closeQuietly(server)
            closeQuietly(current)
            current = null
            writer?.interrupt()
            writer = null
            outbox.clear()
            thread.also { thread = null }
        } ?: return
        stopping.interrupt()
        stopping.join(JOIN_TIMEOUT_MS)
    }

    private fun listen() {
        var attempt = 0
        while (running) {
            val server = ServerSocket()
            synchronized(lock) {
                if (!running) return closeQuietly(server)
                this.server = server
            }
            try {
                server.reuseAddress = true
                server.bind(InetSocketAddress(LOOPBACK, port))
                attempt = 0
                while (running) take(server.accept())
            } catch (_: IOException) {
                // A taken port, or a listener that broke or was stopped: both end in a retry below.
            } finally {
                closeQuietly(server)
            }
            try {
                Thread.sleep(backoff.delayMillis(attempt++))
            } catch (_: InterruptedException) {
                return
            }
        }
    }

    /** Makes [socket] the link, closing the one before, and reads it on a thread of its own. */
    private fun take(socket: Socket) {
        val before = synchronized(lock) {
            if (!running) return closeQuietly(socket)
            current.also { current = socket }
        }
        closeQuietly(before)
        Thread({ read(socket) }, "cockpit-link-reader").apply {
            isDaemon = true
            start()
        }
    }

    private fun read(socket: Socket) {
        report(socket, LinkEvent.Connected)
        try {
            socket.getInputStream().bufferedReader(Charsets.UTF_8).forEachLine { report(socket, LinkEvent.Line(it)) }
        } catch (_: IOException) {
            // A broken or replaced link: it ends here either way.
        } finally {
            closeQuietly(socket)
        }
        synchronized(lock) {
            if (current !== socket) return
            current = null
            if (running) onEvent(LinkEvent.Lost)
        }
    }

    private fun report(socket: Socket, event: LinkEvent) {
        synchronized(lock) {
            if (running && current === socket) onEvent(event)
        }
    }

    private fun closeQuietly(socket: java.io.Closeable?) {
        try {
            socket?.close()
        } catch (_: IOException) {
        }
    }

    private companion object {
        const val JOIN_TIMEOUT_MS = 2_000L

        /**
         * IPv4 loopback, as the contract names it: adbd opens its `tcp:` streams there. Not
         * getLoopbackAddress(), which is ::1 on Android.
         */
        val LOOPBACK: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    }
}
