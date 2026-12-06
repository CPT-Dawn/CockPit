package dev.cptdawn.cockpit

import androidx.compose.foundation.background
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
import androidx.compose.ui.unit.sp
import dev.cptdawn.cockpit.panel.FullView
import dev.cptdawn.cockpit.panel.LocalPass
import dev.cptdawn.cockpit.panel.Pass
import dev.cptdawn.cockpit.panel.Palette

private val big = TextStyle(color = Palette.text, fontSize = 64.sp, textAlign = TextAlign.Center)
private val small = TextStyle(color = Palette.dim, fontSize = 28.sp, textAlign = TextAlign.Center)

/** What the tablet shows: black without a link, the full view with readings, a plea to update on a newer Snapshot version. */
@Composable
fun CockPit(screen: Screen, telemetry: Telemetry) {
    // Over the still view, the live one adds only the full view's motion.
    val live = LocalPass.current == Pass.LIVE
    when (screen) {
        Screen.LinkLost -> if (!live) Box(Modifier.fillMaxSize().background(Color.Black))
        is Screen.UpdateApp -> if (!live) Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                BasicText("Update the app", style = big)
                BasicText("The Host sends Snapshot version ${screen.version}; this app reads version $SNAPSHOT_VERSION.", style = small)
            }
        }
        is Screen.Readings -> FullView(screen, telemetry)
    }
}
