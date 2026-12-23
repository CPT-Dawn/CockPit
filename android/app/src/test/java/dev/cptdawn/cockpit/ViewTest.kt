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
    fun theFullViewFollowsThePcsBacklightFromAFifteenPercentFloor() {
        assertEquals(0.15f, View.FULL.brightness(own = 102, pc = 0.0), 0.0001f)
        // The PC's dimmest step: 15 % + 85 % of 1 %, a hair over the floor.
        assertEquals(0.1585f, View.FULL.brightness(own = 102, pc = 0.01), 0.0001f)
        assertEquals(0.575f, View.FULL.brightness(own = 102, pc = 0.5), 0.0001f)
        assertEquals(1f, View.FULL.brightness(own = 102, pc = 1.0), 0.0001f)
        // The tablet's own setting no longer counts while the PC leads.
        assertEquals(0.575f, View.FULL.brightness(own = 0, pc = 0.5), 0.0001f)
    }

    @Test
    fun theFollowedBrightnessRisesWithEachTenthOfAPercentOfThePcsAndStaysWithinFifteenAndAHundredPercent() {
        // Linear and unrounded, so no whole-percent step swallows a small change of the PC's.
        assertEquals(0.4679f, View.FULL.brightness(own = 102, pc = 0.374), 0.00001f)
        var last = 0f
        for (permille in 0..1000) {
            val followed = View.FULL.brightness(own = 102, pc = permille / 1000.0)
            assertEquals("at $permille ‰", true, followed >= 0.15f - 0.0001f && followed <= 1f + 0.0001f)
            if (permille > 0) assertEquals("at $permille ‰", true, followed > last)
            last = followed
        }
    }

    @Test
    fun standbyFollowingThePcShadesWhatItsBacklightCannotDimBelowFifteenPercent() {
        // The PC at full: Standby's backlight takes a third, as it does of the tablet's own.
        assertEquals(1f / 3, View.STANDBY.brightness(own = 102, pc = 1.0), 0.0001f)
        assertEquals(0f, View.STANDBY.scrim(own = 102, pc = 1.0), 0.0001f)
        // The PC at 30 %, the tablet at 40.5 %: the backlight stops at 15 %, the shade takes the rest.
        assertEquals(0.15f, View.STANDBY.brightness(own = 102, pc = 0.3), 0.0001f)
        assertEquals(1 - (0.405f / 3) / 0.15f, View.STANDBY.scrim(own = 102, pc = 0.3), 0.0001f)
        // The PC at its darkest: the backlight stays at 15 %, and the shade halves the light.
        assertEquals(0.15f, View.STANDBY.brightness(own = 102, pc = 0.0), 0.0001f)
        assertEquals(0.5f, View.STANDBY.scrim(own = 102, pc = 0.0), 0.0001f)
    }

    @Test
    fun aDimmerPcNeverGetsABrighterStandby() {
        var last = 0f
        for (percent in 0..100) {
            val pc = percent / 100.0
            val full = View.FULL.brightness(own = 102, pc = pc)
            val backlight = View.STANDBY.brightness(own = 102, pc = pc)
            val light = backlight * (1 - View.STANDBY.scrim(own = 102, pc = pc))
            assertEquals("at $percent %", true, backlight >= 0.15f - 0.0001f)
            assertEquals("at $percent %", true, light <= full / 2 + 0.0001f)
            assertEquals("at $percent %", true, light >= last - 0.0001f)
            last = light
        }
    }

    @Test
    fun theTabletFollowsTheBacklightOfEachSnapshotAndKeepsItsOwnWithoutOne() {
        fun line(system: String) = LinkEvent.Line("""{"version": 1, "generated_at": "2026-12-06T18:00:00Z", "system": $system}""")
        val following = Screen.LinkLost.after(line("""{"backlight_fraction": 0.5}"""))
        assertEquals(0.575f, following.brightness(own = 102), 0.0001f)
        val dimmed = following.after(line("""{"backlight_fraction": 0.25}"""))
        assertEquals(0.3625f, dimmed.brightness(own = 102), 0.0001f)
        // A Host that sends none: the tablet's own setting again.
        assertEquals(-1f, dimmed.after(line("{}")).brightness(own = 102))
        assertEquals(-1f, dimmed.after(line("""{"backlight_fraction": "0.5"}""")).brightness(own = 102))
        assertEquals(0f, dimmed.after(LinkEvent.Lost).brightness(own = 102))
    }

    @Test
    fun blackIsAtMinimumBrightness() {
        assertEquals(0f, View.BLACK.brightness(own = 102))
    }
}
