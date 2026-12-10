package dev.cptdawn.cockpit

import dev.cptdawn.cockpit.panel.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rotor's turn, kept on the clock across Snapshots (see Spin.kt). */
class TurnTest {
    private val second = 1_000_000_000L

    @Test
    fun theAngleRunsOnFromWhereItStoodWhenTheSpeedChanges() {
        val turn = Turn()
        assertTrue(turn.set(90f, 0L))
        assertEquals(45f, turn.degreesAt(second / 2), 0.001f)
        // Twice as fast from 1 s on, from the 90 degrees it reached.
        assertTrue(turn.set(180f, second))
        assertEquals(180f, turn.degreesAt(second + second / 2), 0.001f)
        // 90 + 2 s at 180: once round and back to 90.
        assertEquals(90f, turn.degreesAt(3 * second), 0.001f)
    }

    @Test
    fun aSnapshotThatBarelyMovesTheSpeedLeavesTheTurnAlone() {
        val turn = Turn()
        turn.set(600f, 0L)
        // 3000 RPM read as 3100 is within the slack: no restart, so no slipped frame.
        assertFalse(turn.set(620f, second))
        assertEquals(600f, turn.degreesPerSecond, 0f)
        assertTrue(turn.set(700f, second))
        // Stopping and starting always count.
        assertTrue(turn.set(0f, 2 * second))
        // Stopped where it stood at 2 s: 600 (240) plus a second at 700, 940, which is 220.
        assertEquals(220f, turn.degreesAt(5 * second), 0.001f)
        assertTrue(turn.set(10f, 5 * second))
    }
}
