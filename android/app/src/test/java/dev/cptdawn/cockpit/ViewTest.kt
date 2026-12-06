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
    fun standbyIsDimAndBlackIsAtMinimumBrightness() {
        // The full view keeps the tablet's own brightness: Android's BRIGHTNESS_OVERRIDE_NONE.
        assertEquals(-1f, View.FULL.brightness)
        assertEquals(-1f, View.UPDATE_APP.brightness)
        assertEquals(0f, View.BLACK.brightness)
        assertEquals(true, View.STANDBY.brightness > 0f && View.STANDBY.brightness <= 0.2f)
    }
}
