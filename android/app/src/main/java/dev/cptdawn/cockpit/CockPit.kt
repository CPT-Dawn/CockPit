package dev.cptdawn.cockpit

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val clock = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)
private val big = TextStyle(color = Color.White, fontSize = 64.sp, textAlign = TextAlign.Center)
private val small = TextStyle(color = Color.White, fontSize = 32.sp, textAlign = TextAlign.Center)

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
            is Screen.Readings -> Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                BasicText(clock.format(screen.time.atZone(ZoneId.systemDefault())), style = big)
                BasicText("CPU " + (screen.cpuLoadPercent?.let { "%.0f %%".format(Locale.ROOT, it) } ?: "--"), style = small)
                BasicText(
                    screen.ram?.let { "RAM %s used · %s available".format(Locale.ROOT, gib(it.usedBytes), gib(it.availableBytes)) } ?: "RAM --",
                    style = small,
                )
            }
        }
    }
}

private fun gib(bytes: Long): String = "%.1f GiB".format(Locale.ROOT, bytes / 1_073_741_824.0)
