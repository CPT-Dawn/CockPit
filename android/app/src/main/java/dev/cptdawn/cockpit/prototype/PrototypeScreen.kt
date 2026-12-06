package dev.cptdawn.cockpit.prototype

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.util.Locale
import kotlinx.coroutines.delay

/** A prototype build's whole screen: the fake Snapshot stream, one sample a second, in the chosen layout. */
@Composable
fun PrototypeScreen(showing: Showing) {
    val started = remember { System.currentTimeMillis() }
    var now by remember { mutableStateOf(Instant.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000 - System.currentTimeMillis() % 1_000)
            now = Instant.now()
        }
    }
    val elapsed = now.toEpochMilli() - started
    val sample = remember(elapsed / 1_000) { FakeFeed.sample(elapsed / 1_000, now) }
    val one = when (showing) {
        is Showing.One -> showing
        Showing.Tour -> tourStop(elapsed)
    }
    Prototype(sample, one, touring = showing == Showing.Tour)
}

/** One prototype at 1280×800, labelled in its bottom margin so the owner knows which it is. */
@Composable
fun Prototype(sample: Sample, one: Showing.One, touring: Boolean = false) {
    DesignFrame(dimmed = one.view == View.STANDBY) {
        when (one.layout) {
            Layout.BRIDGE -> Bridge(sample, one.view)
            Layout.HORIZON -> Horizon(sample, one.view)
            Layout.CONSOLE -> Console(sample, one.view)
        }
        Box(Modifier.fillMaxSize().padding(end = 18.dp, bottom = 2.dp), contentAlignment = Alignment.BottomEnd) {
            val name = one.layout.name.lowercase(Locale.ROOT)
            val letter = 'A' + one.layout.ordinal
            Txt("prototype $letter · $name · ${one.view.name.lowercase(Locale.ROOT)}" + if (touring) " · tour" else "", 10.sp, Nebula.muted)
        }
    }
}
