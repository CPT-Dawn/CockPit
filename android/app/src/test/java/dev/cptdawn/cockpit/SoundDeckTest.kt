package dev.cptdawn.cockpit

import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.percentOffset
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The sound deck's volume slider and speaker icon from the app's socket (see [AppOnLinkTest]). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-mdpi")
class SoundDeckTest : AppOnLinkTest() {
    private val full = example("v1/full.json")

    /** [full] with its default output at [volume], muted or not, its [answer] if any, and with or without its track. */
    private fun with(volume: Double, muted: Boolean = false, answer: String? = null, track: Boolean = true): String {
        val doc = Json.parseToJsonElement(full).jsonObject.toMutableMap()
        doc["sound"] = buildJsonObject {
            put("output", buildJsonObject {
                put("name", "Headphones")
                put("volume", volume)
                put("muted", muted)
            })
        }
        doc.remove("answer")
        if (answer != null) doc["answer"] = Json.parseToJsonElement(answer)
        if (!track) doc.remove("track")
        return JsonObject(doc).toString()
    }

    private val slider get() = compose.onNodeWithTag("volume")
    private val speaker get() = compose.onNodeWithTag("speaker")

    /** Every Command the app writes within [millis] of the last. */
    private fun java.net.Socket.commands(millis: Int = 300): List<JsonObject> = generateSequence { heard(millis) }.map { Json.parseToJsonElement(it).jsonObject }.toList()

    private val JsonObject.level: Double get() = getValue("level").jsonPrimitive.double

    @Test
    fun draggingTheSliderWritesThrottledVolumeCommandsAndShowsPendingUntilASnapshotShowsTheLast() {
        connect().use { host ->
            host.send(with(0.4))
            slider.assert(state("40%"))

            // A one-second drag from 10 % to 90 %.
            slider.performTouchInput { swipe(percentOffset(0.1f, 0.5f), percentOffset(0.9f, 0.5f), durationMillis = 1_000) }
            settle()
            val commands = host.commands()

            // About ten a second: one as the finger lands, one each 100 ms after, and the last where it lifts.
            assertTrue("${commands.size} Commands in a 1 s drag", commands.size in 9..12)
            assertTrue(commands.all { it["version"] == JsonPrimitive(1) && it["command"] == JsonPrimitive("volume") && it.keys == setOf("version", "id", "command", "level") })
            assertEquals(commands.size, commands.map { it.id }.toSet().size)
            val levels = commands.map { it.level }
            assertEquals(0.1, levels.first(), 0.011)
            assertEquals(0.9, levels.last(), 0.011)
            assertTrue("levels climb with the finger: $levels", levels.zipWithNext().all { (a, b) -> a < b })
            assertTrue("never louder than 100 %: $levels", levels.all { it in 0.0..1.0 })
            slider.assert(state("pending"))

            // A Snapshot that shows a level the drag passed through settles nothing.
            host.send(with(levels[3], answer = """{"id":"${commands[3].id}","ok":true}"""))
            slider.assert(state("pending"))

            host.send(with(levels.last(), answer = """{"id":"${commands.last().id}","ok":true}"""))
            slider.assert(state("${(levels.last() * 100).toInt()}%"))
            assertNull(host.heard(300))
        }
    }

    @Test
    fun aDragSendsNoFasterThanTheThrottle() {
        connect().use { host ->
            host.send(with(0.4))
            // A slow drag, three seconds across the whole slider.
            slider.performTouchInput { swipe(percentOffset(0f, 0.5f), percentOffset(1f, 0.5f), durationMillis = 3_000) }
            settle()
            // About ten a second, as the spec asks: some thirty.
            val count = host.commands().size
            assertTrue("$count Commands in a 3 s drag", count in 28..33)
        }
    }

    @Test
    fun aTapOnTheSliderSendsOneVolumeCommandAndAFailedAnswerFlashesItBack() {
        connect().use { host ->
            host.send(with(0.4))
            slider.performTouchInput { click(percentOffset(0.7f, 0.5f)) }
            settle()
            val command = host.command()
            assertEquals(0.7, command.level, 0.011)
            assertNull("one tap, one Command", host.heard(300))
            slider.assert(state("pending"))

            host.send(with(0.4, answer = """{"id":"${command.id}","ok":false,"error":"cannot set the volume"}"""))
            slider.assert(state("flash"))
            settle(1_000)
            slider.assert(state("40%"))
        }
    }

    @Test
    fun aSnapshotFromBeforeTheLastCommandWasCarriedOutSettlesNothing() {
        connect().use { host ->
            host.send(with(0.4))
            // Up to 70 %, then back to 40 % before the first is answered.
            slider.performTouchInput { click(percentOffset(0.7f, 0.5f)) }
            settle()
            val up = host.command()
            slider.performTouchInput { click(percentOffset(0.4f, 0.5f)) }
            settle()
            val back = host.command()
            assertEquals(0.4, back.level, 0.011)

            // A beat sent before either was carried out shows 40 %, but answers neither.
            host.send(with(0.4))
            slider.assert(state("pending"))
            // Nor does the first's answer settle the last.
            host.send(with(0.7, answer = """{"id":"${up.id}","ok":true}"""))
            slider.assert(state("pending"))
            // So the last one's failure still shows.
            host.send(with(0.7, answer = """{"id":"${back.id}","ok":false,"error":"cannot set the volume"}"""))
            slider.assert(state("flash"))
        }
    }

    @Test
    fun tappingTheSpeakerMutesTheOutputAndShowsPendingUntilASnapshotShowsIt() {
        connect().use { host ->
            host.send(with(0.4, muted = false))
            speaker.assert(state("on"))

            speaker.performClick()
            settle()
            val mute = host.command()
            assertEquals(JsonPrimitive("output_mute"), mute["command"])
            assertEquals(JsonPrimitive(true), mute["muted"])
            assertNull("one tap, one Command", host.heard(300))
            speaker.assert(state("pending"))

            // An ok answer alone settles nothing: the Snapshot must show the output muted.
            host.send(with(0.4, muted = false, answer = """{"id":"${mute.id}","ok":true}"""))
            speaker.assert(state("pending"))
            host.send(with(0.4, muted = true, answer = """{"id":"${mute.id}","ok":true}"""))
            speaker.assert(state("muted"))

            speaker.performClick()
            settle()
            assertEquals(JsonPrimitive(false), host.command()["muted"])
        }
    }

    @Test
    fun withNothingPlayingTheControlsStayAndAPcWithoutAnOutputHasNone() {
        connect().use { host ->
            host.send(with(0.4, track = false))
            compose.onNodeWithText("NOTHING PLAYING").assertExists()
            slider.assertExists()
            speaker.assertExists()

            host.send(example("v1/readings-missing.json"))
            compose.onAllNodesWithTag("volume").assertCountEquals(0)
            compose.onAllNodesWithTag("speaker").assertCountEquals(0)
            compose.onNodeWithText("No output").assertExists()
        }
    }
}
