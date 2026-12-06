package dev.cptdawn.cockpit.prototype

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShowingTest {
    @Test
    fun anOrdinaryBuildShowsNoPrototype() {
        assertNull(showing(prototypesBuilt = false, prototype = "horizon", view = "standby"))
    }

    @Test
    fun aPrototypeBuildLaunchedPlainlyToursEveryLayout() {
        assertEquals(Showing.Tour, showing(prototypesBuilt = true, prototype = null, view = null))
    }

    @Test
    fun launchExtrasPickOneLayoutAndView() {
        assertEquals(
            Showing.One(Layout.HORIZON, View.STANDBY),
            showing(prototypesBuilt = true, prototype = "horizon", view = "standby"),
        )
        assertEquals(Showing.One(Layout.BRIDGE, View.FULL), showing(prototypesBuilt = true, prototype = "bridge", view = null))
    }

    @Test
    fun anUnknownPrototypeNameFallsBackToTheTour() {
        assertEquals(Showing.Tour, showing(prototypesBuilt = true, prototype = "nope", view = "full"))
    }

    @Test
    fun theTourShowsEachLayoutFullThenInStandbyAndLoops() {
        val stops = (0 until 7).map { tourStop(it * TOUR_STOP_MILLIS) }
        assertEquals(
            listOf(
                Showing.One(Layout.BRIDGE, View.FULL),
                Showing.One(Layout.BRIDGE, View.STANDBY),
                Showing.One(Layout.HORIZON, View.FULL),
                Showing.One(Layout.HORIZON, View.STANDBY),
                Showing.One(Layout.CONSOLE, View.FULL),
                Showing.One(Layout.CONSOLE, View.STANDBY),
                Showing.One(Layout.BRIDGE, View.FULL),
            ),
            stops,
        )
        assertEquals(Showing.One(Layout.BRIDGE, View.FULL), tourStop(TOUR_STOP_MILLIS - 1))
    }
}
