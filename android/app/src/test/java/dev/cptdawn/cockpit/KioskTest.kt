package dev.cptdawn.cockpit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KioskTest {
    /** A tablet as the CockPit sees it, holding what was set instead of applying it. */
    private class FakeTablet(override var isDeviceOwner: Boolean) : Tablet {
        override var isPinned = false
        var lockTaskPackages = emptyList<String>()
        var home: String? = null
        var keyguardDisabled = false
        var statusBarDisabled = false
        val globals = mutableMapOf<String, String>()
        var barsShown = true
        var systemDialogOpen = false
        var keptAwake = false
        var wakes = 0

        override fun allowLockTask(packages: List<String>) { lockTaskPackages = packages }
        override fun makeHome(activity: String) { home = activity }
        override fun disableKeyguard() { keyguardDisabled = true }
        override fun disableStatusBar() { statusBarDisabled = true }
        override fun putGlobal(name: String, value: String) { globals[name] = value }
        override fun pin() { isPinned = lockTaskPackages.contains("dev.cptdawn.cockpit") }
        override fun keepAwake(awake: Boolean) { keptAwake = awake }
        override fun wake() { wakes++ }
        override fun hideSystemBars() { barsShown = false }
        override fun closeSystemDialogs() { systemDialogOpen = false }
    }

    @Test
    fun asDeviceOwnerTheCockPitPinsItselfAsHomeWithNoSystemUiAndNoCableKeepsItAwake() {
        val tablet = FakeTablet(isDeviceOwner = true)

        Kiosk(tablet).resumed()

        assertTrue(tablet.isPinned)
        assertFalse(tablet.barsShown)
        assertEquals(listOf("dev.cptdawn.cockpit"), tablet.lockTaskPackages)
        assertEquals("dev.cptdawn.cockpit.MainActivity", tablet.home)
        assertTrue(tablet.keyguardDisabled)
        assertTrue(tablet.statusBarDisabled)
        assertEquals(mapOf("stay_on_while_plugged_in" to "0"), tablet.globals)
    }

    @Test
    fun theScreenMayGoOffWithoutAPcAndItsFirstViewSwitchesItOn() {
        val tablet = FakeTablet(isDeviceOwner = true)
        val kiosk = Kiosk(tablet)

        kiosk.shows(View.BLACK)
        assertFalse(tablet.keptAwake)
        assertEquals(0, tablet.wakes)

        kiosk.shows(View.FULL)
        assertTrue(tablet.keptAwake)
        assertEquals(1, tablet.wakes)

        kiosk.shows(View.BLACK)
        assertFalse(tablet.keptAwake)
        assertEquals("going black wakes nothing", 1, tablet.wakes)
    }

    @Test
    fun aScreenSwitchedOffByHandStaysOffWhileThePcRuns() {
        val tablet = FakeTablet(isDeviceOwner = true)
        val kiosk = Kiosk(tablet)
        kiosk.shows(View.BLACK)
        kiosk.shows(View.FULL)

        kiosk.shows(View.FULL)
        kiosk.shows(View.STANDBY)
        kiosk.shows(View.FULL)

        assertEquals("only the first view after black wakes it", 1, tablet.wakes)
        assertTrue(tablet.keptAwake)
    }

    @Test
    fun withoutDeviceOwnerTheCockPitRunsFullScreenAsAPlainAppAndNeverPins() {
        val tablet = FakeTablet(isDeviceOwner = false)

        Kiosk(tablet).resumed()

        assertFalse(tablet.isPinned)
        assertFalse(tablet.barsShown)
        assertEquals(emptyList<String>(), tablet.lockTaskPackages)
        assertNull(tablet.home)
        assertFalse(tablet.keyguardDisabled)
        assertFalse(tablet.statusBarDisabled)
        assertEquals(emptyMap<String, String>(), tablet.globals)
    }

    @Test
    fun provisioningWhileTheCockPitRunsPinsItAtTheNextResume() {
        val tablet = FakeTablet(isDeviceOwner = false)
        val kiosk = Kiosk(tablet)
        kiosk.resumed()

        tablet.isDeviceOwner = true // bun run provision, then its am start resumes the activity
        kiosk.resumed()

        assertTrue(tablet.isPinned)
        assertEquals("dev.cptdawn.cockpit.MainActivity", tablet.home)
    }

    @Test
    fun systemBarsRevealedByAnEdgeSwipeAreHiddenAgainAtOnce() {
        val tablet = FakeTablet(isDeviceOwner = true)
        val kiosk = Kiosk(tablet)
        kiosk.resumed()

        tablet.barsShown = true
        kiosk.systemBarsShown()

        assertFalse(tablet.barsShown)
    }

    @Test
    fun aSystemDialogThatTakesFocusFromThePinnedCockPitIsClosed() {
        val tablet = FakeTablet(isDeviceOwner = true)
        val kiosk = Kiosk(tablet)
        kiosk.resumed()

        tablet.systemDialogOpen = true // say, the power menu from a long press
        kiosk.focusChanged(hasFocus = false)

        assertFalse(tablet.systemDialogOpen)
    }

    @Test
    fun anUnprovisionedCockPitLeavesSystemDialogsAlone() {
        val tablet = FakeTablet(isDeviceOwner = false)
        val kiosk = Kiosk(tablet)
        kiosk.resumed()

        tablet.systemDialogOpen = true
        kiosk.focusChanged(hasFocus = false)

        assertTrue(tablet.systemDialogOpen)
    }
}
