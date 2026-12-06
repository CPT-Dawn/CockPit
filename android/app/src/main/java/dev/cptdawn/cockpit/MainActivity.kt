package dev.cptdawn.cockpit

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.cptdawn.cockpit.prototype.PrototypeScreen
import dev.cptdawn.cockpit.prototype.showing

/** Shows the CockPit. The link runs while the activity is visible and keeps no state of its own. */
class MainActivity : ComponentActivity() {
    private var screen by mutableStateOf<Screen>(Screen.LinkLost)

    private val link = Link { event -> runOnUiThread { screen = screen.after(event) } }

    // Throwaway (CockPit#6): a build made with COCKPIT_PROTOTYPES=1 shows the layout prototypes
    // instead, fed by a fake Snapshot stream, and never links to the Host.
    private var prototyping = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val prototype = showing(BuildConfig.PROTOTYPES, intent.getStringExtra("prototype"), intent.getStringExtra("view"))
        prototyping = prototype != null
        if (prototype != null) setContent { PrototypeScreen(prototype) } else setContent { CockPit(screen) }
    }

    override fun onStart() {
        super.onStart()
        if (!prototyping) link.start()
    }

    override fun onStop() {
        link.stop()
        screen = Screen.LinkLost
        super.onStop()
    }
}
