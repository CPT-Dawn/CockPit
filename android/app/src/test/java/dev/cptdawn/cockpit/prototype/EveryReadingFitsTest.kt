package dev.cptdawn.cockpit.prototype

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Every text on every prototype, full and Standby, is shown whole: none cut short, none outside its panel or the screen. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-mdpi")
class EveryReadingFitsTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun everyLayoutShowsEveryReadingWhole() {
        val start = Instant.parse("2026-12-06T18:00:01.250Z")
        var shown by mutableStateOf(Showing.One(Layout.BRIDGE, View.FULL))
        var sample by mutableStateOf(FakeFeed.sample(0, start))
        val audit = LayoutAudit()
        compose.setContent {
            CompositionLocalProvider(LocalAudit provides audit) { Prototype(sample, shown) }
        }
        val problems = mutableListOf<String>()
        for (tick in listOf(0L, 30L, 300L)) for (layout in Layout.entries) for (view in View.entries) {
            sample = FakeFeed.sample(tick, start.plusSeconds(tick))
            shown = Showing.One(layout, view)
            compose.waitForIdle()
            problems += audit.problems().map { "$layout $view tick $tick: $it" }
        }
        assertEquals(emptyList<String>(), problems.distinct())
    }
}
