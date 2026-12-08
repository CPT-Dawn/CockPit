package dev.cptdawn.cockpit

import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The sound deck's camera switch and Standby's camera icon from the app's socket (see [AppOnLinkTest]). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-mdpi")
class CameraSwitchTest : AppOnLinkTest() {
    /** The Snapshot [path] with its camera [on] and [inUse] (none when [on] is null), and its [answer] if any. */
    private fun with(path: String, on: Boolean?, inUse: Boolean = false, answer: String? = null): String {
        val doc = Json.parseToJsonElement(example(path)).jsonObject.toMutableMap()
        val sound = doc.getValue("sound").jsonObject.toMutableMap()
        // One switch at a time: the mic has its own tests.
        sound.remove("mic")
        if (on == null) {
            sound.remove("camera")
        } else {
            sound["camera"] = buildJsonObject {
                put("on", on)
                put("in_use", inUse)
            }
        }
        doc["sound"] = JsonObject(sound)
        doc.remove("answer")
        if (answer != null) doc["answer"] = Json.parseToJsonElement(answer)
        return JsonObject(doc).toString()
    }

    private val switch get() = compose.onNodeWithTag("camera")

    @Test
    fun tappingTheSwitchWritesOneCameraCommandAndShowsPendingUntilASnapshotShowsIt() {
        connect().use { host ->
            host.send(with("v1/full.json", on = true))
            switch.assert(state("on"))

            switch.performClick()
            settle()
            val off = host.command()
            assertEquals(setOf("version", "id", "command", "on"), off.keys)
            assertEquals(JsonPrimitive("camera"), off["command"])
            assertEquals(JsonPrimitive(false), off["on"])
            assertNull("one tap, one Command", host.heard(300))
            switch.assert(state("pending"))

            // An ok answer alone settles nothing: the Snapshot must show the camera off.
            host.send(with("v1/full.json", on = true, answer = """{"id":"${off.id}","ok":true}"""))
            switch.assert(state("pending"))
            host.send(with("v1/full.json", on = false, answer = """{"id":"${off.id}","ok":true}"""))
            switch.assert(state("off"))

            switch.performClick()
            settle()
            assertEquals(JsonPrimitive(true), host.command()["on"])
        }
    }

    @Test
    fun aFailedAnswerFlashesTheSwitchBackToTheSnapshotsState() {
        connect().use { host ->
            host.send(with("v1/full.json", on = true))
            switch.performClick()
            settle()
            val off = host.command()

            host.send(with("v1/full.json", on = true, answer = """{"id":"${off.id}","ok":false,"error":"no camera"}"""))
            switch.assert(state("flash"))
            settle(FLASH_MILLIS + 100)
            switch.assert(state("on"))
        }
    }

    @Test
    fun theSwitchReadsLiveWhileTheCameraIsInUseAndAPcWithoutACameraHasNone() {
        connect().use { host ->
            host.send(with("v1/full.json", on = true, inUse = true))
            switch.assert(state("live"))
            compose.onNodeWithText("LIVE").assertExists()

            host.send(with("v1/full.json", on = true))
            switch.assert(state("on"))
            compose.onAllNodesWithText("LIVE").assertCountEquals(0)

            host.send(with("v1/full.json", on = null))
            compose.onAllNodesWithTag("camera").assertCountEquals(0)
        }
    }

    @Test
    fun standbyShowsTheCameraIconWhileTheCameraIsOnOrInUse() {
        connect().use { host ->
            host.send(with("v1/standby.json", on = true))
            compose.onNodeWithContentDescription("Camera on").assertExists()
            compose.onAllNodesWithTag("camera").assertCountEquals(0)

            host.send(with("v1/standby.json", on = true, inUse = true))
            compose.onNodeWithContentDescription("Camera in use").assertExists()

            host.send(with("v1/standby.json", on = false))
            compose.onAllNodesWithContentDescription("Camera on").assertCountEquals(0)
            compose.onAllNodesWithContentDescription("Camera in use").assertCountEquals(0)

            host.send(with("v1/standby.json", on = null))
            compose.onAllNodesWithContentDescription("Camera on").assertCountEquals(0)
        }
    }
}
