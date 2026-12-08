package dev.cptdawn.cockpit

import androidx.compose.ui.test.assert
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import dev.cptdawn.cockpit.panel.rotorDegreesPerSecond
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The fan bays' standing rulings (#56, kept by #77): CUSTOM, its first tap, and the rotor's gearing. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-mdpi")
class FansTest : AppOnLinkTest() {
    private val full = example("v1/full.json")

    /** [full] with its fans at a custom speed: the Host sends no mode for one set elsewhere. */
    private val custom: String
        get() {
            val doc = Json.parseToJsonElement(full).jsonObject.toMutableMap()
            doc["fans"] = JsonObject(doc.getValue("fans").jsonObject - "mode")
            doc.remove("answer")
            return JsonObject(doc).toString()
        }

    @Test
    fun aCustomSpeedReadsCustomAndItsFirstTapAsksForMax() {
        connect().use { host ->
            host.send(custom)
            compose.onNodeWithTag("fan-bay:cpu").assert(state("custom"))
            compose.onNodeWithTag("fan-bay:gpu").assert(state("custom"))

            compose.onNodeWithTag("fan-bay:cpu").performClick()
            settle()
            val command = Json.parseToJsonElement(host.heard() ?: error("no Command")).jsonObject
            assertEquals("fan_mode", command["command"]?.jsonPrimitive?.content)
            assertEquals("max", command["mode"]?.jsonPrimitive?.content)
            assertNull("one tap, one Command", host.heard(300))
        }
    }

    @Test
    fun theRotorTurnsOnceForEveryThirtyTurnsOfTheRealFan() {
        // 3000 RPM is 50 turns a second; a thirtieth of that is 100 RPM drawn, 600 degrees a second.
        assertEquals(600f, rotorDegreesPerSecond(3_000), 0.001f)
        assertEquals(30f, rotorDegreesPerSecond(150), 0.001f)
        // A fan the Host could not read stands still.
        assertEquals(0f, rotorDegreesPerSecond(null), 0f)
    }
}
