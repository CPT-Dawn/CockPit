package dev.cptdawn.cockpit

import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.percentOffset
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

/** The sound deck's mic switch from the app's socket (see [AppOnLinkTest]). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-mdpi")
class MicSwitchTest : AppOnLinkTest() {
    private val full = example("v1/full.json")
    private val standby = example("v1/standby.json")

    /** [example] with its mic muted or not and recording or not (none with [mic] false), and its [answer] if any. */
    private fun with(example: String, muted: Boolean = false, recording: Boolean = false, answer: String? = null, mic: Boolean = true): String {
        val doc = Json.parseToJsonElement(example).jsonObject.toMutableMap()
        val sound = doc.getValue("sound").jsonObject.toMutableMap()
        // One switch at a time: the camera has its own tests.
        sound.remove("camera")
        if (mic) {
            sound["mic"] = buildJsonObject {
                put("muted", muted)
                put("recording", recording)
            }
        } else {
            sound.remove("mic")
        }
        doc["sound"] = JsonObject(sound)
        doc.remove("answer")
        if (answer != null) doc["answer"] = Json.parseToJsonElement(answer)
        return JsonObject(doc).toString()
    }

    private val switch get() = compose.onNodeWithTag("mic")

    @Test
    fun tappingTheSwitchWritesMicMuteShowsPendingAndSettlesOnTheSnapshot() {
        connect().use { host ->
            host.send(with(full, muted = false))
            switch.assert(state("on"))

            switch.performClick()
            settle()
            val mute = host.command()
            assertEquals(setOf("version", "id", "command", "muted"), mute.keys)
            assertEquals(JsonPrimitive("mic_mute"), mute["command"])
            assertEquals(JsonPrimitive(true), mute["muted"])
            assertNull("one tap, one Command", host.heard(300))
            switch.assert(state("pending"))

            // An ok answer alone settles nothing: the Snapshot must show every source muted.
            host.send(with(full, muted = false, answer = """{"id":"${mute.id}","ok":true}"""))
            switch.assert(state("pending"))
            host.send(with(full, muted = true, answer = """{"id":"${mute.id}","ok":true}"""))
            switch.assert(state("off"))

            switch.performClick()
            settle()
            val unmute = host.command()
            assertEquals(JsonPrimitive(false), unmute["muted"])
            host.send(with(full, muted = false, answer = """{"id":"${unmute.id}","ok":true}"""))
            switch.assert(state("on"))
        }
    }

    @Test
    fun aFailedAnswerFlashesTheSwitchBack() {
        connect().use { host ->
            host.send(with(full, muted = true))
            switch.performClick()
            settle()
            val unmute = host.command()
            assertEquals(JsonPrimitive(false), unmute["muted"])

            host.send(with(full, muted = true, answer = """{"id":"${unmute.id}","ok":false,"error":"cannot unmute the mic"}"""))
            switch.assert(state("flash"))
            settle(1_000)
            switch.assert(state("off"))
        }
    }

    @Test
    fun whileAnyAppRecordsTheSwitchReadsLiveWhoeverUnmutedIt() {
        connect().use { host ->
            host.send(with(full, muted = false, recording = false))
            compose.onAllNodesWithText("LIVE").assertCountEquals(0)
            compose.onAllNodesWithText("ON").assertCountEquals(1)

            host.send(with(full, muted = false, recording = true))
            switch.assert(state("live"))
            compose.onAllNodesWithText("LIVE").assertCountEquals(1)

            // Muted, a mic something still records from has its own look: OFF and crossed, in the red
            // recording glow, so a tap reads as "already muted".
            host.send(with(full, muted = true, recording = true))
            switch.assert(state("off, live"))
            compose.onAllNodesWithText("LIVE").assertCountEquals(0)
            compose.onAllNodesWithText("OFF").assertCountEquals(1)

            host.send(with(full, muted = true, recording = false))
            switch.assert(state("off"))
            compose.onAllNodesWithText("OFF").assertCountEquals(1)
        }
    }

    @Test
    fun tappingAMutedMicThatAnAppRecordsFromUnmutesIt() {
        connect().use { host ->
            host.send(with(full, muted = true, recording = true))
            switch.assert(state("off, live"))

            switch.performClick()
            settle()
            val unmute = host.command()
            assertEquals(JsonPrimitive(false), unmute["muted"])
            host.send(with(full, muted = false, recording = true, answer = """{"id":"${unmute.id}","ok":true}"""))
            switch.assert(state("live"))
        }
    }

    @Test
    fun aPcWithoutAMicGetsNoSwitch() {
        connect().use { host ->
            host.send(with(full, mic = false))
            compose.onAllNodesWithTag("mic").assertCountEquals(0)
        }
    }

    @Test
    fun standbyTakesNoTouchAndShowsTheMicIconWhileItIsLive() {
        connect().use { host ->
            host.send(with(standby, recording = true))
            compose.onNodeWithContentDescription("Mic live").assertExists()
            compose.onAllNodesWithTag("mic").assertCountEquals(0)
            compose.onRoot().performTouchInput {
                for (x in listOf(0.5f, 0.75f, 0.9f, 0.95f)) for (y in listOf(0.85f, 0.9f)) click(percentOffset(x, y))
            }
            settle()
            assertNull(host.heard(300))

            host.send(with(standby, recording = false))
            compose.onAllNodesWithContentDescription("Mic live").assertCountEquals(0)
        }
    }
}
