package dev.cptdawn.cockpit.stage

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The sky keeps its light off words, and only there. */
class HushTest {
    private val hush = Hush()

    @Test
    fun noLightShowsOnAWordAndAllOfItALittleWayOff() {
        hush.keep(listOf(Rect(100f, 100f, 200f, 120f)))
        assertEquals("on the word", 0f, hush.at(150f, 110f), 0f)
        assertTrue("beside it", hush.at(212f, 110f) in .2f..(.8f))
        assertEquals("away from it", 1f, hush.at(240f, 110f), 0f)
    }

    @Test
    fun theNearestOfTwoWordsDecides() {
        hush.keep(listOf(Rect(100f, 100f, 200f, 120f), Rect(210f, 100f, 300f, 120f)))
        assertEquals(0f, hush.at(205f, 110f), 0f)
    }

    @Test
    fun aWordThatLeavesGivesItsLightBack() {
        hush.keep(listOf(Rect(100f, 100f, 200f, 120f)))
        hush.keep(emptyList())
        assertEquals(1f, hush.at(150f, 110f), 0f)
    }

    @Test
    fun wordsOffTheEdgeAreHarmless() {
        hush.keep(listOf(Rect(-90f, -50f, -40f, -30f), Rect(1_250f, 580f, 1_400f, 900f), Rect(20f, 700f, 90f, 720f)))
        assertEquals(1f, hush.at(640f, 300f), 0f)
        assertEquals(0f, hush.at(1_270f, 595f), 0f)
    }
}
