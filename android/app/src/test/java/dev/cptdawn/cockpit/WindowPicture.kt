package dev.cptdawn.cockpit

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.test.ext.junit.rules.ActivityScenarioRule

/**
 * The window as a picture, drawn straight from its decor view: the frame loop never idles, so the
 * test rule's own capture would wait forever. Callers stop the clock (`mainClock.autoAdvance = false`),
 * advance it and wait for idle first.
 */
fun AndroidComposeTestRule<ActivityScenarioRule<ComponentActivity>, ComponentActivity>.windowPicture(): Bitmap {
    val view = activity.window.decorView
    val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
    view.draw(Canvas(picture))
    return picture
}
