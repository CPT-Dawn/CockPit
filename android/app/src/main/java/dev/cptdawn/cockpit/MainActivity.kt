package dev.cptdawn.cockpit

import android.app.ActivityManager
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

/**
 * Shows the CockPit. The link runs while the activity is visible and keeps no state of its own.
 * As device owner it pins itself in lock-task mode (Kiosk); it never reacts to touch or keys.
 */
class MainActivity : ComponentActivity() {
    private var screen by mutableStateOf<Screen>(Screen.LinkLost)

    private val link = Link { event -> runOnUiThread { screen = screen.after(event) } }

    private var pin = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pin = Kiosk.lockDown(AndroidDevicePolicy(this))
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent { CockPit(screen) }
    }

    override fun onStart() {
        super.onStart()
        link.start()
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
        val activities = getSystemService(ActivityManager::class.java)
        if (pin && activities.lockTaskModeState == ActivityManager.LOCK_TASK_MODE_NONE) startLockTask()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun onStop() {
        link.stop()
        screen = Screen.LinkLost
        super.onStop()
    }

    // The CockPit only shows: every touch, swipe and key ends here, unhandled.
    override fun dispatchTouchEvent(event: MotionEvent) = true

    override fun dispatchGenericMotionEvent(event: MotionEvent) = true

    override fun dispatchTrackballEvent(event: MotionEvent) = true

    override fun onKeyDown(keyCode: Int, event: KeyEvent) = true

    override fun onKeyUp(keyCode: Int, event: KeyEvent) = true

    override fun onKeyLongPress(keyCode: Int, event: KeyEvent) = true

    /** Android 8.1 predates WindowInsetsController, so the immersive flags are the way. */
    @Suppress("DEPRECATION")
    private fun hideSystemBars() {
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
            View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
    }
}
