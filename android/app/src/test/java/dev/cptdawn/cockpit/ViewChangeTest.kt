package dev.cptdawn.cockpit

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewChangeTest {
    private val steps = mutableListOf<String>()
    private var down: (() -> Unit)? = null
    private val change = ViewChange(
        present = { steps += "present " + it.view },
        fall = { steps += "fall"; down = it },
        drop = { steps += "drop" },
        rise = { steps += "rise" },
    )

    private fun readings(presence: Presence) = Screen.Readings(time = Instant.EPOCH, cpuLoadPercent = null, ram = null, presence = presence)

    private fun landed() {
        val then = down ?: error("no fall")
        down = null
        then()
    }

    @Test
    fun the_first_screen_and_each_one_in_the_same_view_show_at_once() {
        change.show(Screen.LinkLost)
        change.show(Screen.LinkLost)
        assertEquals(listOf("present BLACK", "present BLACK"), steps)
    }

    @Test
    fun out_of_black_the_veil_is_down_already_and_only_rises() {
        change.show(Screen.LinkLost)
        steps.clear()
        change.show(readings(Presence.ACTIVE))
        assertEquals(listOf("drop", "present FULL", "rise"), steps)
    }

    @Test
    fun the_full_view_dips_through_black_into_standby_with_the_latest_screen_behind_the_veil() {
        change.show(Screen.LinkLost)
        change.show(readings(Presence.ACTIVE))
        steps.clear()
        change.show(readings(Presence.IDLE))
        change.show(readings(Presence.LOCKED))
        assertTrue(change.falling)
        assertEquals(listOf("fall"), steps)
        landed()
        assertFalse(change.falling)
        assertEquals(listOf("fall", "present STANDBY", "rise"), steps)
    }

    @Test
    fun a_cut_to_black_overtakes_a_fall_whose_landing_then_does_nothing() {
        change.show(Screen.LinkLost)
        change.show(readings(Presence.ACTIVE))
        change.show(readings(Presence.IDLE))
        steps.clear()
        change.cut(Screen.LinkLost)
        landed()
        assertEquals(listOf("present BLACK", "drop"), steps)
        assertFalse(change.falling)
    }
}
