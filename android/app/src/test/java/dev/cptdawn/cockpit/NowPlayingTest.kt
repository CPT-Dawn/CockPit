package dev.cptdawn.cockpit

import androidx.compose.ui.test.assert
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.percentOffset
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The sound deck's track area as a Control, from the app's socket (see [AppOnLinkTest]). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-mdpi")
class NowPlayingTest : AppOnLinkTest() {
    private val full = example("v1/full.json")

    /**
     * [full] with its track titled [title] at [positionMs], playing or paused, or none when [title]
     * is null, and its [answer] if any.
     */
    private fun with(title: String? = "Song A", playing: Boolean = true, positionMs: Long = 61_250, answer: String? = null): String {
        val doc = Json.parseToJsonElement(full).jsonObject.toMutableMap()
        if (title == null) {
            doc.remove("track")
        } else {
            val track = doc.getValue("track").jsonObject.toMutableMap()
            track["title"] = JsonPrimitive(title)
            track["playing"] = JsonPrimitive(playing)
            track["position_ms"] = JsonPrimitive(positionMs)
            doc["track"] = JsonObject(track)
        }
        doc.remove("answer")
        if (answer != null) doc["answer"] = Json.parseToJsonElement(answer)
        return JsonObject(doc).toString()
    }

    private fun ok(command: JsonObject) = """{"id":"${command.id}","ok":true}"""

    private val trackArea get() = compose.onNodeWithTag("track")
    private val slider get() = compose.onNodeWithTag("volume")

    private val JsonObject.name: String get() = getValue("command").jsonPrimitive.content

    /** Every Command the app writes within [millis] of the last. */
    private fun java.net.Socket.commands(millis: Int = 300): List<JsonObject> = generateSequence { heard(millis) }.map { Json.parseToJsonElement(it).jsonObject }.toList()

    @Test
    fun aTapPlaysOrPausesAndShowsPendingUntilASnapshotShowsIt() {
        connect().use { host ->
            host.send(with(playing = true))
            trackArea.assert(state("playing"))

            trackArea.performTouchInput { click() }
            settle()
            val command = host.command()
            assertEquals(setOf("version", "id", "command"), command.keys)
            assertEquals("play_pause", command.name)
            trackArea.assert(state("pending"))
            // A second tap while the first is pending sends nothing.
            trackArea.performTouchInput { click() }
            settle()
            assertNull("one Command while pending", host.heard(300))

            // An ok answer alone settles nothing: the Snapshot must show the track paused.
            host.send(with(playing = true, answer = ok(command)))
            trackArea.assert(state("pending"))
            host.send(with(playing = false, answer = ok(command)))
            trackArea.assert(state("paused"))
        }
    }

    @Test
    fun aPauseThatHandsTheTrackAreaToAnotherPlayingPlayerShowsItDone() {
        connect().use { host ->
            host.send(with("Song A", playing = true))
            trackArea.performTouchInput { click() }
            settle()
            val command = host.command()
            assertEquals("play_pause", command.name)

            // Another player was playing too: once Song A pauses, the Host follows it instead.
            host.send(with("Song B", playing = true, answer = ok(command)))
            trackArea.assert(state("playing"))

            // And a pause after which no player is followed is done too.
            trackArea.performTouchInput { click() }
            settle()
            val again = host.command()
            host.send(with(title = null, answer = ok(again)))
            trackArea.assert(state("nothing"))
        }
    }

    @Test
    fun aSwipeLeftSkipsToTheNextTrackAndASwipeRightGoesBack() {
        connect().use { host ->
            host.send(with("Song A"))

            trackArea.performTouchInput { swipeLeft() }
            settle()
            val next = host.command()
            assertEquals("next", next.name)
            assertNull("one swipe, one Command", host.heard(300))
            trackArea.assert(state("pending"))
            host.send(with("Song B", positionMs = 0, answer = ok(next)))
            trackArea.assert(state("playing"))
            // Half a minute into it.
            host.send(with("Song B", positionMs = 30_000))

            trackArea.performTouchInput { swipeRight() }
            settle()
            val previous = host.command()
            assertEquals("previous", previous.name)
            assertNull("one swipe, one Command", host.heard(300))
            // Back to the start of the same track, as a player does past its first seconds.
            host.send(with("Song B", positionMs = 0, answer = ok(previous)))
            trackArea.assert(state("playing"))
        }
    }

    @Test
    fun anOkAnswerSettlesASkipThatChangesNothing() {
        connect().use { host ->
            host.send(with("Song A"))
            // The last track of a list: next leaves the player where it was.
            trackArea.performTouchInput { swipeLeft() }
            settle()
            val next = host.command()
            assertEquals("next", next.name)
            host.send(with("Song A", answer = ok(next)))
            trackArea.assert(state("playing"))
            settle(PENDING_MILLIS + FLASH_MILLIS)
            trackArea.assert(state("playing"))

            // A player that ignores previous changes nothing either.
            trackArea.performTouchInput { swipeRight() }
            settle()
            val previous = host.command()
            assertEquals("previous", previous.name)
            host.send(with("Song A", answer = ok(previous)))
            trackArea.assert(state("playing"))
            settle(PENDING_MILLIS + FLASH_MILLIS)
            trackArea.assert(state("playing"))
        }
    }

    @Test
    fun aFailedAnswerFlashesTheTrackArea() {
        connect().use { host ->
            host.send(with("Song A"))
            trackArea.performTouchInput { swipeLeft() }
            settle()
            val next = host.command()
            host.send(with("Song A", answer = """{"id":"${next.id}","ok":false,"error":"nothing playing"}"""))
            trackArea.assert(state("flash"))
            settle(1_000)
            trackArea.assert(state("playing"))
        }
    }

    @Test
    fun withNothingPlayingTheGesturesSendNothing() {
        connect().use { host ->
            host.send(with(title = null))
            trackArea.assert(state("nothing"))
            trackArea.performTouchInput { click() }
            trackArea.performTouchInput { swipeLeft() }
            trackArea.performTouchInput { swipeRight() }
            settle()
            assertNull(host.heard(300))
            trackArea.assert(state("nothing"))
        }
    }

    @Test
    fun aDragOnTheVolumeSliderNeverCountsAsASwipe() {
        connect().use { host ->
            host.send(with("Song A"))
            // Leftward and rightward, as a swipe would go, but on the slider.
            slider.performTouchInput { swipe(percentOffset(0.95f, 0.5f), percentOffset(0.05f, 0.5f), durationMillis = 300) }
            settle()
            slider.performTouchInput { swipe(percentOffset(0.05f, 0.5f), percentOffset(0.95f, 0.5f), durationMillis = 300) }
            settle()
            val commands = host.commands()
            assertTrue("the drags sent volume Commands", commands.isNotEmpty())
            assertTrue("only volume Commands: ${commands.map { it.name }}", commands.all { it.name == "volume" })
            trackArea.assert(state("playing"))
        }
    }
}
