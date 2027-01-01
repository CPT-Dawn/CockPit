package dev.cptdawn.cockpit

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule

/**
 * The app from its socket: a stand-in Host dials the app, sends Snapshots, and reads the Command
 * lines the drawn view writes back when it is touched. Each test of a Control extends it.
 */
abstract class AppOnLinkTest {
    @get:Rule
    val compose = createComposeRule()

    private val contract = File(System.getProperty("cockpit.contract") ?: "../../contract")

    /** The contract's example at [path] under examples/, on one line as the Host sends it. */
    protected fun example(path: String) = File(contract, "examples/$path").readText().replace("\n", "")

    private val loopback = InetAddress.getByName("127.0.0.1")
    private val port = ServerSocket(0, 1, loopback).use { it.localPort }
    private val events = LinkedBlockingQueue<LinkEvent>()
    private val link = Link(port = port, backoff = Backoff(firstMillis = 20, maxMillis = 200)) { events.put(it) }
    private val controls = Controls(send = link::send)
    private lateinit var screen: MutableState<Screen>
    private val telemetry = Telemetry()

    @After
    fun stopLink() = link.stop()

    /** Shows the CockPit as the activity does, with the link's events read on the test's (the UI) thread. */
    protected fun show() {
        compose.mainClock.autoAdvance = false
        screen = mutableStateOf(Screen.LinkLost)
        compose.setContent { CockPit(screen.value, telemetry, controls = controls) }
        link.start()
    }

    /** Takes in the link's next event as the activity does. */
    protected fun next(): LinkEvent {
        val event = events.poll(5, TimeUnit.SECONDS) ?: error("no link event within 5 s")
        screen.value = screen.value.after(event)
        (screen.value as? Screen.Readings)?.let { telemetry.heard(it, nanos = 0) }
        controls.after(event, screen.value)
        settle()
        return event
    }

    protected fun settle(millis: Long = 100) {
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(millis)
        compose.waitForIdle()
    }

    protected fun dial(): Socket {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (true) {
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(loopback, port), 1_000)
                return socket
            } catch (e: IOException) {
                socket.close()
                if (System.nanoTime() > deadline) throw e
                Thread.sleep(20)
            }
        }
    }

    /** Shows the CockPit and dials it, as the Host does. */
    protected fun connect(): Socket {
        show()
        val host = dial()
        assertEquals(LinkEvent.Connected, next())
        return host
    }

    protected fun Socket.send(line: String) {
        getOutputStream().write("$line\n".toByteArray())
        getOutputStream().flush()
        next()
    }

    /** The next line the app writes up the link within [millis], or null. */
    protected fun Socket.heard(millis: Int = 2_000): String? {
        soTimeout = millis
        val bytes = StringBuilder()
        return try {
            while (true) {
                val b = getInputStream().read()
                if (b == -1) return null
                if (b == '\n'.code) return bytes.toString()
                bytes.append(b.toChar())
            }
            @Suppress("UNREACHABLE_CODE") null
        } catch (_: SocketTimeoutException) {
            null
        }
    }

    /** The next Command the app writes up the link within [millis], or an error. */
    protected fun Socket.command(millis: Int = 2_000): JsonObject = Json.parseToJsonElement(heard(millis) ?: error("no Command")).jsonObject

    /** A Command's id. */
    protected val JsonObject.id: String get() = getValue("id").jsonPrimitive.content

    /** Matches a Control whose state reads [value]. */
    protected fun state(value: String) = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, value)
}
