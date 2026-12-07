package dev.cptdawn.cockpit.panel

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import dev.cptdawn.cockpit.LinkEvent
import dev.cptdawn.cockpit.Screen
import dev.cptdawn.cockpit.Telemetry
import dev.cptdawn.cockpit.after
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A graph draws a series only once its samples make a line: one sample, or two Snapshots two seconds
 * apart (a sliver of a pixel on a five-minute sparkline, which reads as a stray tick), leave it blank.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-mdpi")
class GraphTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val contract = File(System.getProperty("cockpit.contract") ?: "../../contract")

    private val base = Screen.LinkLost.after(LinkEvent.Line(File(contract, "examples/v1/full.json").readText())) as Screen.Readings

    /** Hears [samples] Snapshots two seconds apart, draws the CPU temperature's graph on black and counts the pixels it lit. */
    private fun litPixels(samples: Int, sparkline: Boolean): Int = litPixels(List(samples) { 50.0 + 10 * it }, sparkline)

    /** As above, a Snapshot for each of [temperatures], null where the Host left the temperature out. */
    private fun litPixels(temperatures: List<Double?>, sparkline: Boolean): Int = litColumns(temperatures, sparkline).sum()

    /** As above, the pixels lit in each column of the graph, left to right. */
    private fun litColumns(temperatures: List<Double?>, sparkline: Boolean): IntArray {
        val telemetry = Telemetry()
        val samples = temperatures.size
        for ((i, celsius) in temperatures.withIndex()) {
            val at = base.generatedAt.minusSeconds(2L * (samples - 1 - i))
            telemetry.heard(base.copy(generatedAt = at, time = at, cpuTemperatureCelsius = celsius), nanos = -2_000_000_000L * (samples - 1 - i))
        }
        var bounds = Rect.Zero
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalMotion provides rememberMotion(telemetry)) {
                Box(Modifier.size(120.dp, 40.dp).background(Color.Black).onGloballyPositioned { bounds = it.boundsInWindow() }) {
                    val reading = telemetry.cpuTemperature
                    val series = listOf(Series(reading.history, reading.glide, Color.White))
                    if (sparkline) {
                        Graph(series, { 100f }, Modifier.size(120.dp, 40.dp), floor = { 0f }, fill = false, grid = false, dot = false)
                    } else {
                        Graph(series, { 100f }, Modifier.size(120.dp, 40.dp), grid = false)
                    }
                }
            }
        }
        // Mid-glide: the head is still easing in from where it started.
        compose.mainClock.advanceTimeBy(300)
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(picture))
        val left = bounds.left.toInt()
        val lit = IntArray(bounds.right.toInt() - left)
        for (y in bounds.top.toInt() until bounds.bottom.toInt()) {
            for (x in left until bounds.right.toInt()) {
                if (picture.getPixel(x, y) and 0xFFFFFF != 0) lit[x - left]++
            }
        }
        return lit
    }

    @Test
    fun aSparklineWithOneSampleDrawsNothing() {
        assertEquals(0, litPixels(samples = 1, sparkline = true))
    }

    @Test
    fun aGraphWithOneSampleDrawsNothingNotEvenItsDot() {
        assertEquals(0, litPixels(samples = 1, sparkline = false))
    }

    @Test
    fun aSparklineWithTwoSamplesTwoSecondsApartDrawsNoTick() {
        assertEquals(0, litPixels(samples = 2, sparkline = true))
    }

    @Test
    fun aSparklineWhoseTwoSamplesFollowAMinuteOfGapDrawsNoTick() {
        assertEquals(0, litPixels(List<Double?>(30) { null } + listOf(60.0, 70.0), sparkline = true))
    }

    @Test
    fun aSparklineOfShortRunsAcrossAGapDrawsNoTick() {
        assertEquals(0, litPixels(listOf<Double?>(55.0) + List<Double?>(29) { null } + listOf(60.0, 70.0), sparkline = true))
    }

    @Test
    fun aSparklineWithTwoMinutesOfSamplesDrawsItsLine() {
        val lit = litPixels(samples = 60, sparkline = true)
        assertTrue("lit $lit pixels", lit > 0)
    }

    @Test
    fun fiveMinutesOfSamplesSpanTheWholeGraph() {
        // Five minutes of Snapshots two seconds apart: the line runs from the left edge to the right.
        val columns = litColumns(List(151) { 50.0 }, sparkline = true)
        val first = columns.indexOfFirst { it > 0 }
        assertTrue("the line starts at column $first of ${columns.size}", first in 0..columns.size / 20)
        assertTrue("the line reaches the right edge", columns.takeLast(columns.size / 20).any { it > 0 })
    }
}
