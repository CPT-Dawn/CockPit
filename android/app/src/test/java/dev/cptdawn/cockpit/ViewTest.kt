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
    fun standbyShadesWhatItsBacklightCannotDim() {
        // A third of the light: the backlight gives it all at the usual settings.
        assertEquals(0f, View.STANDBY.scrim(own = 102), 0.0001f)
        assertEquals(0f, View.STANDBY.scrim(own = 10), 0.0001f)
        // At 4 the backlight halves to 2; the shade takes off another third.
        assertEquals(1f / 3, View.STANDBY.scrim(own = 4), 0.0001f)
        // At the lowest steps the backlight cannot dim at all: the shade halves the light.
        assertEquals(0.5f, View.STANDBY.scrim(own = 1), 0.0001f)
        assertEquals(0.5f, View.STANDBY.scrim(own = 0), 0.0001f)
    }

    @Test
    fun standbyIsDimmerThanTheFullViewAtEverySetting() {
        for (own in 0..255) {
            val backlight = View.STANDBY.brightness(own) * 255
            val share = (if (own == 0) 1f else backlight / own) * (1 - View.STANDBY.scrim(own))
            assertEquals("at $own", true, share <= 0.5f + 0.001f)
        }
    }

    @Test
    fun onlyStandbyIsShaded() {
        for (view in listOf(View.FULL, View.BLACK, View.UPDATE_APP)) assertEquals(0f, view.scrim(own = 1))
    }

    @Test
    fun blackIsAtMinimumBrightness() {
        assertEquals(0f, View.BLACK.brightness(own = 102))
    }
}
