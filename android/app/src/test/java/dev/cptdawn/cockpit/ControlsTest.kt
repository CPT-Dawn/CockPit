package dev.cptdawn.cockpit

import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.percentOffset
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import java.net.Socket
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The fan Control from the app's socket (see [AppOnLinkTest]). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-mdpi")
class ControlsTest : AppOnLinkTest() {
    private val full = example("v1/full.json")
    private val standby = example("v1/standby.json")
    private val noFans = example("v1/readings-missing.json")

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
    fun aSnapshotThatAnswersNoCommandYetSettlesNothingThoughItShowsTheChange() {
        connect().use { host ->
            host.send(with(full, "auto"))
            bay("cpu").performClick()
            settle()
            val id = Json.parseToJsonElement(host.heard()!!).jsonObject["id"]!!.jsonPrimitive.content

            // Max set elsewhere, measured before the Host carried the tap out.
            host.send(with(full, "max"))
            bay("cpu").assert(state("pending"))
            host.send(with(full, "max", """{"id":"$id","ok":true}"""))
            bay("cpu").assert(state("max"))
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
