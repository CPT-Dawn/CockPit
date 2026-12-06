package dev.cptdawn.cockpit

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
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
import java.time.format.DateTimeFormatter
import java.util.Locale

private val clock = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)
private val big = TextStyle(color = Color.White, fontSize = 64.sp, textAlign = TextAlign.Center)
/** The text size lines are measured at before they are fitted, in dp. */
private const val REFERENCE_DP = 100f
private val small = TextStyle(color = Color.White, fontSize = 28.sp, textAlign = TextAlign.Center)

/** The tracer bullet's view: plain text, no gauges yet. */
@Composable
fun CockPit(screen: Screen) {
    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        when (screen) {
            Screen.LinkLost -> Unit
            is Screen.UpdateApp -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                BasicText("Update the app", style = big)
                BasicText("The Host sends Snapshot version ${screen.version}; this app reads version $SNAPSHOT_VERSION.", style = small)
            }
            is Screen.Readings -> BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                val shown = lines(screen)
                val clockText = clock.format(screen.time.atZone(ZoneId.systemDefault()))
                val density = LocalDensity.current
                val measurer = rememberTextMeasurer()
                // Sized in dp, not sp, so the fit holds whatever font scale the tablet has.
                val reference = with(density) { REFERENCE_DP.dp.toSp() }
                val plain = TextStyle(color = Color.White, lineHeight = LINE_HEIGHT.em, textAlign = TextAlign.Center)
                // Each line's width in multiples of its text size; the clock counts at its own size.
                val widestEm = (shown.map { it to 1 } + (clockText to CLOCK_LINES)).maxOf { (text, scale) ->
                    val px = measurer.measure(text, plain.copy(fontSize = reference), softWrap = false, maxLines = 1).size.width
                    with(density) { px.toDp().value } / REFERENCE_DP * scale
                }
                val sizeDp = lineSizeDp(maxHeight.value, maxWidth.value, shown.size, widestEm)
                val size = with(density) { sizeDp.dp.toSp() }
                val line = plain.copy(fontSize = size)
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy((sizeDp * ROW_GAP).dp),
                ) {
                    BasicText(
                        clockText,
                        style = line.copy(fontSize = size * CLOCK_LINES),
                        maxLines = 1,
                    )
                    shown.forEach { BasicText(it, style = line, maxLines = 1, softWrap = false) }
                }
            }
        }
    }
}
