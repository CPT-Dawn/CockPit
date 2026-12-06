package dev.cptdawn.cockpit

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import java.time.ZoneId

private val big = TextStyle(color = Color.White, fontSize = 64.sp, textAlign = TextAlign.Center)
/** The text size lines are measured at before they are fitted, in dp. */
private const val REFERENCE_DP = 100f
private val small = TextStyle(color = Color.White, fontSize = 28.sp, textAlign = TextAlign.Center)
private val dim = Color(0xFFA7B1C6)

/** Nebula Cockpit's tone colours. */
private fun Tone.color(): Color =
    when (this) {
        Tone.OK -> Color(0xFF4CF5B5)
        Tone.BUSY -> Color(0xFF5AD7FF)
        Tone.WARN -> Color(0xFFFFB86C)
        Tone.CRITICAL -> Color(0xFFFF5C7C)
        Tone.MUTED -> dim
    }

/** The plain view: the clock, the track and the readings on the left, the bar feed on the right. */
@Composable
fun CockPit(screen: Screen) {
    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        when (screen) {
            Screen.LinkLost -> Unit
            is Screen.UpdateApp -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                BasicText("Update the app", style = big)
                BasicText("The Host sends Snapshot version ${screen.version}; this app reads version $SNAPSHOT_VERSION.", style = small)
            }
            is Screen.Readings -> Row(Modifier.fillMaxSize().padding(8.dp)) {
                val zone = ZoneId.systemDefault()
                val left = listOf(dateText(screen, zone) to Color.White) +
                    listOfNotNull(screen.track?.let { trackText(it) to Color.White }) +
                    lines(screen).map { it to Color.White }
                Fitted(left, clock = clockText(screen, zone), modifier = Modifier.weight(1f))
                screen.feed?.let { feed ->
                    val zoneNow = screen.utcOffset ?: zone
                    Fitted(glance(feed, screen.time, zoneNow).map { it.text to it.tone.color() }, clock = null, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

/** A column of lines at the largest size at which all fit, under a clock twice their size. */
@Composable
private fun Fitted(shown: List<Pair<String, Color>>, clock: String?, modifier: Modifier) {
    BoxWithConstraints(modifier.fillMaxHeight(), contentAlignment = Alignment.Center) {
        val density = LocalDensity.current
        val measurer = rememberTextMeasurer()
        // Sized in dp, not sp, so the fit holds whatever font scale the tablet has.
        val reference = with(density) { REFERENCE_DP.dp.toSp() }
        val plain = TextStyle(color = Color.White, lineHeight = LINE_HEIGHT.em, textAlign = TextAlign.Center)
        val clockLines = if (clock == null) 0 else CLOCK_LINES
        // Each line's width in multiples of its text size; the clock counts at its own size.
        val widestEm = (shown.map { it.first to 1 } + listOfNotNull(clock?.let { it to CLOCK_LINES })).maxOfOrNull { (text, scale) ->
            val px = measurer.measure(text, plain.copy(fontSize = reference), softWrap = false, maxLines = 1).size.width
            with(density) { px.toDp().value } / REFERENCE_DP * scale
        } ?: 0f
        val sizeDp = lineSizeDp(maxHeight.value, maxWidth.value, shown.size, widestEm, clockLines)
        val size = with(density) { sizeDp.dp.toSp() }
        val line = plain.copy(fontSize = size)
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy((sizeDp * ROW_GAP).dp),
        ) {
            clock?.let { BasicText(it, style = line.copy(fontSize = size * CLOCK_LINES), maxLines = 1) }
            shown.forEach { (text, color) -> BasicText(text, style = line.copy(color = color), maxLines = 1, softWrap = false) }
        }
    }
}
