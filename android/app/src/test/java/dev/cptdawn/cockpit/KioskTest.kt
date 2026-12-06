package dev.cptdawn.cockpit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KioskTest {
    /** A tablet's device policy as the CockPit sees it, holding what was set instead of applying it. */
    private class FakeTablet(override val isDeviceOwner: Boolean) : DevicePolicy {
        var lockTaskPackages = emptyList<String>()
        var home: String? = null
        var keyguardDisabled = false
        var statusBarDisabled = false
        val globals = mutableMapOf<String, String>()

        override fun allowLockTask(packages: List<String>) { lockTaskPackages = packages }
        override fun makeHome(activity: String) { home = activity }
        override fun disableKeyguard() { keyguardDisabled = true }
        override fun disableStatusBar() { statusBarDisabled = true }
        override fun putGlobal(name: String, value: String) { globals[name] = value }
    }

    @Test
    fun asDeviceOwnerTheCockPitPinsItselfAsHomeWithNoSystemUiAndStaysAwakeWhilePlugged() {
        val tablet = FakeTablet(isDeviceOwner = true)

        val pin = Kiosk.lockDown(tablet)

        assertTrue(pin)
        assertEquals(listOf("dev.cptdawn.cockpit"), tablet.lockTaskPackages)
        assertEquals("dev.cptdawn.cockpit.MainActivity", tablet.home)
        assertTrue(tablet.keyguardDisabled)
        assertTrue(tablet.statusBarDisabled)
        // Settings.Global.STAY_ON_WHILE_PLUGGED_IN: 7 is AC | USB | wireless.
        assertEquals(mapOf("stay_on_while_plugged_in" to "7"), tablet.globals)
    }

    @Test
    fun withoutDeviceOwnerTheCockPitRunsAsAPlainAppAndNeverPins() {
        val tablet = FakeTablet(isDeviceOwner = false)

        val pin = Kiosk.lockDown(tablet)

        assertFalse(pin)
        assertEquals(emptyList<String>(), tablet.lockTaskPackages)
        assertNull(tablet.home)
        assertFalse(tablet.keyguardDisabled)
        assertFalse(tablet.statusBarDisabled)
        assertEquals(emptyMap<String, String>(), tablet.globals)
    }
}
