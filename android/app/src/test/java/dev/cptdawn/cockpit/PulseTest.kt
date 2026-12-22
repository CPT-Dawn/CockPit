package dev.cptdawn.cockpit

import dev.cptdawn.cockpit.stage.Stage
import java.io.File
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The music's line on the Link: told apart from a Snapshot by its head, and read only when it is whole. */
class PulseTest {
    private fun read(line: String) = checkNotNull(Pulse.of(line)) { "no Pulse on $line" }

    @Test
    fun aPulseIsRead() {
        val pulse = read("""{"pulse":{"bands":[255,204,153,102,51,0,0,51],"kick":128}}""")
        assertEquals(1f, pulse.bands[0], 0f)
        assertEquals(.2f, pulse.bands[7], .001f)
        assertEquals(.5f, pulse.kick, .01f)
    }

    @Test
    fun aPulseSaysWhereEachBandLies() {
        val pulse = read("""{"pulse":{"bands":[1,2,3,4,5,6,7,8],"kick":0,"pan":[-100,100,0,50,-25,0,-999,999]}}""")
        assertArrayEquals(floatArrayOf(-1f, 1f, 0f, .5f, -.25f, 0f, -1f, 1f), pulse.pan, .001f)
    }

    @Test
    fun anOlderHostsPulseLiesInTheMiddle() {
        val pulse = read("""{"pulse":{"bands":[1,2,3,4,5,6,7,8],"kick":0}}""")
        assertArrayEquals(FloatArray(8), pulse.pan, 0f)
    }

    @Test
    fun everyExampleOfTheContractIsRead() {
        val examples = checkNotNull(File(contract, "examples/pulse-v1").listFiles())
        assertTrue(examples.isNotEmpty())
        // The Host writes no spaces; the examples are laid out to be read.
        for (example in examples) assertNotNull(example.name, Pulse.of(Json.parseToJsonElement(example.readText()).toString()))
    }

    @Test
    fun aBrokenPulseIsStillNoSnapshotAndMovesNothing() {
        for (line in listOf("""{"pulse":{"bands":[1,2,3],"kick":0}}""", """{"pulse":{"bands":[1,2,3,4,5,6,7,"8"],"kick":0}}""", """{"pulse":{"bands":[1,2,3,4,5,6,7,8]}}""", """{"pulse":{"bands":[1,2,3,4,5,6,7,8],"kick":0,"pan":[1,2,3]}}""", """{"pulse":{"bands":[1,2,3,4,5,6,7,8],"kick":0,"pan":7}}""", """{"pulse":{"bands":[1,""")) {
            assertTrue(line, Pulse.marks(line))
            assertNull(line, Pulse.of(line))
        }
    }

    @Test
    fun everyPulseWaitsForItsFrameAndIsHeardOnce() {
        val stage = Stage()
        stage.hear(Pulse(FloatArray(8), .9f))
        stage.hear(Pulse(FloatArray(8), 0f))
        assertEquals(.9f, stage.pulse()!!.kick, 0f)
        assertEquals(0f, stage.pulse()!!.kick, 0f)
        assertNull("and only once", stage.pulse())
    }

    @Test
    fun aStageThatDoesNotDrawKeepsOnlyTheNewestPulses() {
        val stage = Stage()
        for (i in 1..90) stage.hear(Pulse(FloatArray(8), i / 90f))
        val waiting = generateSequence { stage.pulse() }.toList()
        assertTrue("it kept ${waiting.size}", waiting.size in 2..10)
        assertEquals("the newest is there", 1f, waiting.last().kick, 0f)
    }

    @Test
    fun aMemberThisAppDoesNotKnowIsPassedOver() {
        val pulse = read("""{"pulse":{"bands":[255,0,0,0,0,0,0,0],"kick":255,"added":[1,-2]},"beside":true}""")
        assertEquals(1f, pulse.bands[0], 0f)
        assertEquals(1f, pulse.kick, 0f)
    }

    @Test
    fun aSnapshotIsNoPulse() {
        val line = File(contract, "examples/v1/full.json").readText()
        assertFalse(Pulse.marks(line))
        assertNull(Pulse.of(line))
    }

    @Test
    fun louderThanTheContractAllowsIsLoudest() {
        assertEquals(1f, read("""{"pulse":{"bands":[999,0,0,0,0,0,0,-4],"kick":0}}""").bands[0], 0f)
    }
}
