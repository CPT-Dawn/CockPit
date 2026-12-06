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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val clock = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)
private val big = TextStyle(color = Color.White, fontSize = 64.sp, textAlign = TextAlign.Center)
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
                // Sized in dp, not sp, so the fit holds whatever font scale the tablet has.
                val sizeDp = lineSizeDp(maxHeight.value, shown.size)
                val size = with(LocalDensity.current) { sizeDp.dp.toSp() }
                val line = TextStyle(color = Color.White, fontSize = size, lineHeight = LINE_HEIGHT.em, textAlign = TextAlign.Center)
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy((sizeDp * ROW_GAP).dp),
                ) {
                    BasicText(
                        clock.format(screen.time.atZone(ZoneId.systemDefault())),
                        style = line.copy(fontSize = size * CLOCK_LINES),
                        maxLines = 1,
                    )
                    shown.forEach { BasicText(it, style = line, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                }
            }
        }
    }
}
