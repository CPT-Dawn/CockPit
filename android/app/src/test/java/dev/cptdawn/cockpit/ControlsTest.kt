package dev.cptdawn.cockpit

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.percentOffset
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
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
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The fan Control from the app's socket: a stand-in Host dials the app, sends Snapshots, and reads
 * the Command lines the drawn view writes back when it is touched.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-mdpi")
class ControlsTest {
    @get:Rule
    val compose = createComposeRule()

    private val contract = File(System.getProperty("cockpit.contract") ?: "../../contract")
    private val full = File(contract, "examples/v1/full.json").readText().replace("\n", "")
    private val standby = File(contract, "examples/v1/standby.json").readText().replace("\n", "")
    private val noFans = File(contract, "examples/v1/readings-missing.json").readText().replace("\n", "")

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
    private fun show() {
        compose.mainClock.autoAdvance = false
        screen = mutableStateOf(Screen.LinkLost)
        compose.setContent { CockPit(screen.value, telemetry, controls = controls) }
        link.start()
    }

    /** Takes in the link's next event as the activity does. */
    private fun next(): LinkEvent {
        val event = events.poll(5, TimeUnit.SECONDS) ?: error("no link event within 5 s")
        screen.value = screen.value.after(event)
        (screen.value as? Screen.Readings)?.let { telemetry.heard(it, nanos = 0) }
        controls.after(event, screen.value)
        settle()
        return event
    }

    private fun settle(millis: Long = 100) {
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(millis)
        compose.waitForIdle()
    }

    private fun dial(): Socket {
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

    private fun Socket.send(line: String) {
        getOutputStream().write("$line\n".toByteArray())
        getOutputStream().flush()
        next()
    }

    /** The next line the app writes up the link within [millis], or null. */
    private fun Socket.heard(millis: Int = 2_000): String? {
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

    /** The Snapshot [line] with its fans' mode and its answer set as given. */
    private fun with(line: String, mode: String, answer: String? = null): String {
        val doc = Json.parseToJsonElement(line).jsonObject.toMutableMap()
        val fans = doc.getValue("fans").jsonObject.toMutableMap()
        fans["mode"] = JsonPrimitive(mode)
        doc["fans"] = JsonObject(fans)
        doc.remove("answer")
        if (answer != null) doc["answer"] = Json.parseToJsonElement(answer)
        return JsonObject(doc).toString()
    }

    private fun bay(name: String) = compose.onNodeWithTag("fan-bay:$name")

    private fun state(value: String) = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, value)

    private fun connect(): Socket {
        show()
        val host = dial()
        assertEquals(LinkEvent.Connected, next())
        return host
    }

    @Test
    fun tappingAFanBaySendsOneFanModeCommandAndShowsPendingUntilASnapshotConfirmsIt() {
        connect().use { host ->
            host.send(with(full, "auto"))
            bay("cpu").assert(state("auto"))

            bay("cpu").performClick()
            settle()

            val command = Json.parseToJsonElement(host.heard() ?: error("no Command")).jsonObject
            assertEquals(1, command["version"]?.jsonPrimitive?.content?.toInt())
            assertEquals("fan_mode", command["command"]?.jsonPrimitive?.content)
            assertEquals("max", command["mode"]?.jsonPrimitive?.content)
            val id = command["id"]!!.jsonPrimitive.content
            assertNull("one tap, one Command", host.heard(300))
            bay("cpu").assert(state("pending"))
            bay("gpu").assert(state("pending"))

            // A beat that crossed the Command still shows Auto: the bay stays pending.
            host.send(with(full, "auto"))
            bay("cpu").assert(state("pending"))

            host.send(with(full, "max", """{"id":"$id","ok":true}"""))
            bay("cpu").assert(state("max"))
            bay("gpu").assert(state("max"))
        }
    }

    @Test
    fun aFailedAnswerFlashesTheBayBackToTheRealState() {
        connect().use { host ->
            host.send(with(full, "max"))
            bay("gpu").performClick()
            settle()
            val id = Json.parseToJsonElement(host.heard()!!).jsonObject["id"]!!.jsonPrimitive.content

            host.send(with(full, "max", """{"id":"$id","ok":false,"error":"cannot write fan_speed"}"""))
            bay("gpu").assert(state("flash"))

            settle(1_000)
            bay("gpu").assert(state("max"))
        }
    }

    @Test
    fun anOkAnswerSettlesNothingUntilASnapshotShowsTheChange() {
        connect().use { host ->
            host.send(with(full, "auto"))
            bay("cpu").performClick()
            settle()
            val id = Json.parseToJsonElement(host.heard()!!).jsonObject["id"]!!.jsonPrimitive.content

            // Something put the fans back before the Host measured: the PC still shows Auto.
            host.send(with(full, "auto", """{"id":"$id","ok":true}"""))
            bay("cpu").assert(state("pending"))

            settle(3_000)
            bay("cpu").assert(state("flash"))
            settle(1_000)
            bay("cpu").assert(state("auto"))
        }
    }

    @Test
    fun noAnswerWithinThreeSecondsFlashesTheBayBack() {
        connect().use { host ->
            host.send(with(full, "auto"))
            bay("cpu").performClick()
            settle()
            host.heard()

            settle(2_500)
            bay("cpu").assert(state("pending"))
            settle(700)
            bay("cpu").assert(state("flash"))
            settle(1_000)
            bay("cpu").assert(state("auto"))
        }
    }

    @Test
    fun aReplacedLinkDropsThePendingCommand() {
        show()
        dial().use { older ->
            assertEquals(LinkEvent.Connected, next())
            older.send(with(full, "auto"))
            bay("cpu").performClick()
            settle()
            older.heard()
            bay("cpu").assert(state("pending"))

            dial().use { newer ->
                assertEquals(LinkEvent.Connected, next())
                bay("cpu").assert(state("auto"))
                newer.send(with(full, "auto"))
                bay("cpu").assert(state("auto"))
                assertNull(newer.heard(300))
            }
        }
    }

    @Test
    fun aPcWithoutFanControlGetsNoFanBay() {
        connect().use { host ->
            host.send(noFans)
            compose.onAllNodesWithTag("fan-bay:cpu").assertCountEquals(0)
            compose.onAllNodesWithTag("fan-bay:gpu").assertCountEquals(0)
        }
    }

    @Test
    fun standbyTakesNoTouchAndShowsTheMaxIcon() {
        connect().use { host ->
            host.send(standby)
            compose.onNodeWithContentDescription("Fans on Max").assertExists()
            compose.onAllNodesWithTag("fan-bay:cpu").assertCountEquals(0)
            // Taps anywhere, the fan bays' places included, send nothing.
            compose.onRoot().performTouchInput {
                for (x in listOf(0.1f, 0.25f, 0.5f, 0.75f, 0.9f)) for (y in listOf(0.1f, 0.4f, 0.7f)) click(percentOffset(x, y))
            }
            settle()
            assertNull(host.heard(300))

            // Back in use without Max, the icon goes.
            host.send(with(full, "auto"))
            compose.onAllNodesWithContentDescription("Fans on Max").assertCountEquals(0)
        }
    }
}
