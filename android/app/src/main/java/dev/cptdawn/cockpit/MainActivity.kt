package dev.cptdawn.cockpit

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.cptdawn.cockpit.prototype.PrototypeScreen
import dev.cptdawn.cockpit.prototype.Showing
import dev.cptdawn.cockpit.prototype.showing

/**
 * Shows the CockPit. The link runs while the activity is visible and keeps no state of its own.
 * As device owner it pins itself in lock-task mode (Kiosk). It acts on no touch or key Android
 * hands it; the power button never reaches an app.
 */
class MainActivity : ComponentActivity() {
    private var screen by mutableStateOf<Screen>(Screen.LinkLost)

    private val link = Link { event -> runOnUiThread { screen = screen.after(event) } }

    private val kiosk by lazy { Kiosk(AndroidTablet(this)) }

    // Throwaway (CockPit#6): a build made with COCKPIT_PROTOTYPES=1 shows the layout prototypes
    // instead, fed by a fake Snapshot stream, and never links to the Host. The activity is
    // singleTask, so a later `am start` with other extras arrives in onNewIntent.
    private var prototype by mutableStateOf<Showing?>(null)

    private fun prototypeFor(intent: Intent?) =
        showing(BuildConfig.PROTOTYPES, intent?.getStringExtra("prototype"), intent?.getStringExtra("view"))

    @Suppress("DEPRECATION") // OnSystemUiVisibilityChangeListener: 8.1 has nothing newer.
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.decorView.setOnSystemUiVisibilityChangeListener { visibility ->
            if (visibility and View.SYSTEM_UI_FLAG_FULLSCREEN == 0) kiosk.systemBarsShown()
        }
        prototype = prototypeFor(intent)
        if (prototype != null) setContent { prototype?.let { PrototypeScreen(it) } } else setContent { CockPit(screen) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (prototype != null) prototype = prototypeFor(intent)
    }

    override fun onStart() {
        super.onStart()
        if (prototype == null) link.start()
    }

    override fun onResume() {
        super.onResume()
        kiosk.resumed()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        kiosk.focusChanged(hasFocus)
    }

    override fun onStop() {
        link.stop()
        screen = Screen.LinkLost
        super.onStop()
    }

    // The CockPit only shows: every touch, swipe and key that reaches it ends here, unhandled.
    override fun dispatchTouchEvent(event: MotionEvent) = true

    override fun dispatchGenericMotionEvent(event: MotionEvent) = true

    override fun dispatchTrackballEvent(event: MotionEvent) = true

    override fun onKeyDown(keyCode: Int, event: KeyEvent) = true

    override fun onKeyUp(keyCode: Int, event: KeyEvent) = true

    override fun onKeyLongPress(keyCode: Int, event: KeyEvent) = true
}
