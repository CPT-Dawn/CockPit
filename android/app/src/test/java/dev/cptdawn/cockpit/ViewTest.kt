package dev.cptdawn.cockpit

import org.junit.Assert.assertEquals
import org.junit.Test

/** Which view the CockPit shows, and how bright: presence and the link decide. */
class ViewTest {
    private fun snapshot(presence: String?): LinkEvent.Line {
        val field = presence?.let { """"presence": "$it", """ } ?: ""
        return LinkEvent.Line("""{"version": 1, "generated_at": "2026-12-06T18:00:00Z", $field"system": {}}""")
    }

    private fun Screen.afterAll(vararg events: LinkEvent): Screen = events.fold(this) { screen, event -> screen.after(event) }

    @Test
    fun anActivePcShowsTheFullView() {
        assertEquals(View.FULL, Screen.LinkLost.after(snapshot("active")).view)
    }

    @Test
    fun anIdleOrLockedPcShowsStandby() {
        assertEquals(View.STANDBY, Screen.LinkLost.after(snapshot("idle")).view)
        assertEquals(View.STANDBY, Screen.LinkLost.after(snapshot("locked")).view)
    }

    @Test
    fun activityReturnsStandbyToTheFullView() {
        assertEquals(View.FULL, Screen.LinkLost.afterAll(snapshot("idle"), snapshot("active")).view)
    }

    @Test
    fun aSnapshotWithoutPresenceOrWithAnUnknownOneShowsTheFullView() {
        assertEquals(View.FULL, Screen.LinkLost.after(snapshot(null)).view)
        assertEquals(View.FULL, Screen.LinkLost.after(snapshot("away")).view)
    }

    @Test
    fun aLostLinkGoesBlackFromEitherView() {
        assertEquals(View.BLACK, Screen.LinkLost.view)
        assertEquals(View.BLACK, Screen.LinkLost.afterAll(snapshot("active"), LinkEvent.Lost).view)
        assertEquals(View.BLACK, Screen.LinkLost.afterAll(snapshot("locked"), LinkEvent.Lost).view)
    }

    @Test
    fun aLinkThatComesBackShowsTheViewForThePresenceItBrings() {
        val lost = Screen.LinkLost.afterAll(snapshot("active"), LinkEvent.Lost)
        // Connected alone says nothing about the PC: still black until a Snapshot arrives.
        assertEquals(View.BLACK, lost.after(LinkEvent.Connected).view)
        assertEquals(View.STANDBY, lost.afterAll(LinkEvent.Connected, snapshot("locked")).view)
        assertEquals(View.FULL, lost.afterAll(LinkEvent.Connected, snapshot("active")).view)
    }

    @Test
    fun anUnknownSnapshotVersionAsksForAnUpdate() {
        assertEquals(View.UPDATE_APP, Screen.LinkLost.after(LinkEvent.Line("""{"version": 2}""")).view)
    }

    @Test
    fun theFullViewKeepsTheTabletsOwnBrightness() {
        // Android's BRIGHTNESS_OVERRIDE_NONE: the window leaves the backlight to the tablet's setting.
        assertEquals(-1f, View.FULL.brightness(own = 102))
        assertEquals(-1f, View.UPDATE_APP.brightness(own = 102))
    }

    @Test
    fun standbyDimsToAThirdOfTheTabletsOwnBrightnessButStaysLit() {
        assertEquals(34f / 255, View.STANDBY.brightness(own = 102), 0.0001f)
        assertEquals(85f / 255, View.STANDBY.brightness(own = 255), 0.0001f)
        // A tablet already at its dimmest setting still dims a little, never to dark.
        assertEquals(3f / 255, View.STANDBY.brightness(own = 10), 0.0001f)
        assertEquals(2f / 255, View.STANDBY.brightness(own = 4), 0.0001f)
    }

    @Test
    fun standbyIsNeverBrighterThanTheFullViewAndDimmerWhereverThereIsRoom() {
        for (own in 0..255) {
            val standby = View.STANDBY.brightness(own) * 255
            assertEquals("at $own", true, standby <= own + 0.001f)
            if (own >= 2) assertEquals("at $own", true, standby < own - 0.999f)
            if (own >= 1) assertEquals("at $own", true, standby >= 0.999f)
        }
    }

    @Test
    fun blackIsAtMinimumBrightness() {
        assertEquals(0f, View.BLACK.brightness(own = 102))
    }
}
