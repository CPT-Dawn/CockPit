package dev.cptdawn.cockpit

import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The link to a stand-in Host on a local port, with the screen it leads to. */
class LinkTest {
    private val contract = File(System.getProperty("cockpit.contract") ?: "../../contract")
    private val full = File(contract, "examples/v1/full.json").readText().replace("\n", "")
    private val first = File(contract, "examples/v1/first-sample.json").readText().replace("\n", "")

    private val events = LinkedBlockingQueue<LinkEvent>()
    private var screen: Screen = Screen.LinkLost
    private val loopback = InetAddress.getLoopbackAddress()
    private var link: Link? = null

    private fun startLink(port: Int) =
        Link(host = "127.0.0.1", port = port, backoff = Backoff(firstMillis = 20, maxMillis = 200)) { events.put(it) }
            .also { link = it; it.start() }

    private fun next(): LinkEvent {
        val event = events.poll(5, TimeUnit.SECONDS) ?: error("no link event within 5 s; screen is $screen")
        screen = screen.after(event)
        return event
    }

    /** A stand-in Host that gives up after 5 s instead of hanging the test. */
    private fun listener(port: Int = 0): ServerSocket =
        ServerSocket().apply {
            reuseAddress = true
            soTimeout = 5_000
            bind(InetSocketAddress(loopback, port))
        }

    private fun Socket.send(line: String) {
        getOutputStream().write("$line\n".toByteArray())
        getOutputStream().flush()
    }

    @After
    fun stopLink() {
        link?.stop()
    }

    @Test
    fun showsReadingsFromTheHostsLines() {
        listener().use { host ->
            startLink(host.localPort)
            host.accept().use { conn ->
                assertEquals(LinkEvent.Connected, next())
                conn.send(full)
                next()
            }
        }

        assertEquals(37.5, (screen as Screen.Readings).cpuLoadPercent!!, 0.0)
    }

    @Test
    fun losingTheLinkAndGettingItBackResumesTheDisplay() {
        listener().use { host ->
            startLink(host.localPort)
            host.accept().use { conn ->
                next()
                conn.send(full)
                next()
            }
            assertEquals(LinkEvent.Lost, next())
            assertEquals(Screen.LinkLost, screen)

            host.accept().use { conn ->
                assertEquals(LinkEvent.Connected, next())
                conn.send(first)
                next()
            }
        }

        assertTrue("screen is $screen", screen is Screen.Readings)
        assertEquals(null, (screen as Screen.Readings).cpuLoadPercent)
    }

    @Test
    fun keepsTryingUntilTheHostListens() {
        val port = listener().use { it.localPort }
        startLink(port)
        Thread.sleep(300)
        assertTrue("events before any Host listened: $events", events.isEmpty())

        listener(port).use { host ->
            host.accept().use { conn ->
                assertEquals(LinkEvent.Connected, next())
                conn.send(full)
                next()
            }
        }

        assertTrue("screen is $screen", screen is Screen.Readings)
    }

    @Test
    fun stopsWithoutReportingALostLink() {
        listener().use { host ->
            val link = startLink(host.localPort)
            host.accept().use {
                next()
                link.stop()
            }
        }

        assertEquals(null, events.poll(300, TimeUnit.MILLISECONDS))
    }

    @Test
    fun backoffDoublesUpToItsCeiling() {
        val backoff = Backoff(firstMillis = 250, maxMillis = 5_000)

        assertEquals(listOf(250L, 500L, 1_000L, 2_000L, 4_000L, 5_000L, 5_000L), (0..6).map(backoff::delayMillis))
    }
}
