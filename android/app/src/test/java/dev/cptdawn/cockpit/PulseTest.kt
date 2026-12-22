package dev.cptdawn.cockpit

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The music's line on the Link: told apart from a Snapshot by its head, and read only when it is whole. */
class PulseTest {
    private val contract = File(System.getProperty("cockpit.contract") ?: "../../contract")

    @Test
    fun aPulseIsRead() {
        val pulse = Pulse.of("""{"pulse":{"bands":[255,204,153,102,51,0,0,51],"kick":128}}""")!!
        assertEquals(1f, pulse.bands[0], 0f)
        assertEquals(.2f, pulse.bands[7], .001f)
        assertEquals(.5f, pulse.kick, .01f)
    }

    @Test
    fun aBrokenPulseIsStillNoSnapshotAndMovesNothing() {
        for (line in listOf("""{"pulse":{"bands":[1,2,3],"kick":0}}""", """{"pulse":{"bands":[1,2,3,4,5,6,7,"8"],"kick":0}}""", """{"pulse":{"bands":[1,2,3,4,5,6,7,8]}}""", """{"pulse":{"bands":[1,""")) {
            assertTrue(line, Pulse.marks(line))
            assertNull(line, Pulse.of(line))
        }
    }

    @Test
    fun aKickIsKeptUntilAFrameTakesItWhateverComesAfter() {
        val stage = dev.cptdawn.cockpit.stage.Stage()
        stage.hear(Pulse(FloatArray(8), .9f))
        stage.hear(Pulse(FloatArray(8), 0f))
        assertEquals(.9f, stage.kicked(), 0f)
        assertEquals("and only once", 0f, stage.kicked(), 0f)
    }

    @Test
    fun aSnapshotIsNoPulse() {
        val line = File(contract, "examples/v1/full.json").readText()
        assertFalse(Pulse.marks(line))
        assertNull(Pulse.of(line))
    }

    @Test
    fun louderThanTheContractAllowsIsLoudest() {
        assertEquals(1f, Pulse.of("""{"pulse":{"bands":[999,0,0,0,0,0,0,-4],"kick":0}}""")!!.bands[0], 0f)
    }
}
