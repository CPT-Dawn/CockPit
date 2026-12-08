package dev.cptdawn.cockpit

import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** The app's end of the link, dialled by a stand-in Host on a local port, with the screen it leads to. */
class LinkTest {
    private val contract = File(System.getProperty("cockpit.contract") ?: "../../contract")
    private val full = File(contract, "examples/v1/full.json").readText().replace("\n", "")
    private val first = File(contract, "examples/v1/first-sample.json").readText().replace("\n", "")

    private val events = LinkedBlockingQueue<LinkEvent>()
    private var screen: Screen = Screen.LinkLost
    /** The contract's address for the app: IPv4 loopback, where adbd's streams arrive. */
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val port = ServerSocket(0, 1, loopback).use { it.localPort }
    private var link: Link? = null

    private fun startLink() =
        Link(port = port, backoff = Backoff(firstMillis = 20, maxMillis = 200)) { events.put(it) }
            .also { link = it; it.start() }

    private fun next(): LinkEvent {
        val event = events.poll(5, TimeUnit.SECONDS) ?: error("no link event within 5 s; screen is $screen")
        screen = screen.after(event)
        return event
    }

    /** Dials the app as the Host does through adb, trying for up to 5 s while it starts listening. */
    private fun dial(): Socket {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (true) {
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(loopback, port), 1_000)
                socket.soTimeout = 5_000
                return socket
            } catch (e: IOException) {
                socket.close()
                if (System.nanoTime() > deadline) throw e
                Thread.sleep(20)
            }
        }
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
        startLink()
        dial().use { host ->
            assertEquals(LinkEvent.Connected, next())
            host.send(full)
            next()
        }

        assertEquals(37.5, (screen as Screen.Readings).cpuLoadPercent!!, 0.0)
    }

    @Test
    fun sendWritesALineUpTheCurrentLinkOnlyAndNothingWithoutOne() {
        val link = startLink()
        assertEquals(false, link.send("before"))
        dial().use { older ->
            next()
            dial().use { newer ->
                assertEquals(LinkEvent.Connected, next())
                assertTrue(link.send("""{"version":1,"id":"c1","command":"next"}"""))
                assertEquals("""{"version":1,"id":"c1","command":"next"}""", newer.getInputStream().bufferedReader().readLine())
                assertEquals("the older link is closed, unwritten", -1, older.getInputStream().read())
            }
        }
        assertEquals(LinkEvent.Lost, next())
        assertEquals(false, link.send("after"))
    }

    @Test
    fun losingTheLinkAndGettingItBackResumesTheDisplay() {
        startLink()
        dial().use { host ->
            next()
            host.send(full)
            next()
        }
        assertEquals(LinkEvent.Lost, next())
        assertEquals(Screen.LinkLost, screen)

        dial().use { host ->
            assertEquals(LinkEvent.Connected, next())
            host.send(first)
            next()
        }

        assertTrue("screen is $screen", screen is Screen.Readings)
        assertEquals(null, (screen as Screen.Readings).cpuLoadPercent)
    }

    @Test
    fun aNewerLinkReplacesTheOlderWithoutGoingBlack() {
        startLink()
        dial().use { older ->
            next()
            older.send(full)
            next()

            dial().use { newer ->
                assertEquals(LinkEvent.Connected, next())
                assertEquals("the older link is closed", -1, older.getInputStream().read())
                newer.send(first)
                assertTrue(next() is LinkEvent.Line)
                assertEquals(null, events.poll(300, TimeUnit.MILLISECONDS))
            }
        }

        assertEquals(LinkEvent.Lost, next())
    }

    @Test
    fun listensOnlyOnTheTabletsLoopback() {
        val outside = NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address }
        assumeTrue("this machine has no address beyond its loopback", outside != null)
        startLink()
        dial().use { next() }

        assertThrows(IOException::class.java) {
            Socket().use { it.connect(InetSocketAddress(outside, port), 1_000) }
        }
    }

    @Test
    fun takesNoDialOnTheIpv6Loopback() {
        val ipv6 = InetAddress.getByName("::1")
        val hasIpv6 = runCatching { ServerSocket(0, 1, ipv6).close() }.isSuccess
        assumeTrue("this machine has no IPv6 loopback", hasIpv6)
        startLink()
        dial().use { next() }

        assertThrows(IOException::class.java) {
            Socket().use { it.connect(InetSocketAddress(ipv6, port), 1_000) }
        }
    }

    @Test
    fun keepsTryingUntilItsPortIsFree() {
        val taken = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(loopback, port))
        }
        startLink()
        Thread.sleep(300)
        taken.close()

        dial().use { host ->
            assertEquals(LinkEvent.Connected, next())
            host.send(full)
            next()
        }

        assertTrue("screen is $screen", screen is Screen.Readings)
    }

    @Test
    fun stopsWithoutReportingALostLink() {
        val link = startLink()
        dial().use {
            next()
            link.stop()
        }

        assertEquals(null, events.poll(300, TimeUnit.MILLISECONDS))
    }

    @Test
    fun backoffDoublesUpToItsCeiling() {
        val backoff = Backoff(firstMillis = 250, maxMillis = 5_000)

        assertEquals(listOf(250L, 500L, 1_000L, 2_000L, 4_000L, 5_000L, 5_000L), (0..6).map(backoff::delayMillis))
    }
}
