package dev.cptdawn.cockpit

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Shows the CockPit. The link runs while the activity is visible and keeps no state of its own. */
class MainActivity : ComponentActivity() {
    private var screen by mutableStateOf<Screen>(Screen.LinkLost)

    private val link = Link { event -> runOnUiThread { screen = screen.after(event) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent { CockPit(screen) }
    }

    override fun onStart() {
        super.onStart()
        link.start()
    }

    override fun onStop() {
        link.stop()
        screen = Screen.LinkLost
        super.onStop()
    }
}
