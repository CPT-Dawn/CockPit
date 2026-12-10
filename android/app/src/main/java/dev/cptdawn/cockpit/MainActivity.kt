package dev.cptdawn.cockpit

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Choreographer
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import android.widget.FrameLayout
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.ComposeView
import dev.cptdawn.cockpit.panel.LocalPass
import dev.cptdawn.cockpit.panel.Pass
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.time.ZoneId

/**
 * Shows the CockPit. The link runs while the activity is visible and keeps no state of its own.
 * As device owner it pins itself in lock-task mode (Kiosk). Only the full view takes touch, for its
 * Controls (ADR 0002); Standby and the black screen swallow every touch, and every key is
 * swallowed; the power button never reaches an app.
 */
class MainActivity : ComponentActivity() {
    private var shown by mutableStateOf<Screen>(Screen.LinkLost)

    /** What the live pass shows; every change reaches the still pass a frame later (see [stillScreen]). */
    private var screen: Screen
        get() = shown
        set(value) {
            shown = value
            if (!stillDue) {
                stillDue = true
                Choreographer.getInstance().postFrameCallback(stillCatchUp)
            }
        }

    /**
     * What the still pass shows: [screen], a frame later. A Snapshot recomposes and re-records
     * both passes; on the tablet that is more than a frame's work, so the live pass takes it in
     * one frame and the still pass in the next, and neither frame runs long enough to stutter.
     */
    private var stillScreen by mutableStateOf<Screen>(Screen.LinkLost)
    private var stillDue = false
    private val stillCatchUp = Choreographer.FrameCallback {
        // Posted from a frame callback, this runs in the frame after the live pass's.
        Choreographer.getInstance().postFrameCallback {
            stillDue = false
            stillScreen = screen
        }
    }

    /** The Host's time: the tablet's own clock may never have been set, so it is never read. */
    private val clock = HostClock()

    /** The readings' recent history and motion, kept across link drops so the graphs resume. */
    private val telemetry = Telemetry()

    /** The window brightness the current view asked for; NaN before the first. */
    private var brightness = Float.NaN

    /** The black shade over the readings, where the backlight cannot dim Standby enough. */
    private var scrim by mutableStateOf(0f)

    /**
     * Shows [next]: at the PC's backlight when its Snapshot carries one, else at the tablet's
     * own; dimmed for Standby, and to the minimum when black.
     */
    private fun show(next: Screen) {
        screen = next
        val own = Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, DEFAULT_BRIGHTNESS)
        val wanted = next.brightness(own)
        scrim = next.scrim(own)
        if (wanted != brightness) {
            brightness = wanted
            window.attributes = window.attributes.apply { screenBrightness = wanted }
        }
    }

    /** The tablet's own alerts, from its battery; they join the Host's on every screen with readings. */
    private val battery = Battery()
    private var tabletAlerts = emptyList<Alert>()
    private var tabletBattery: TabletBattery? = null

    /** Android sends the battery's state when it changes, and its last at once on registering. */
    private val batteryWatch = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val tenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE }
            val health = intent.getIntExtra(BatteryManager.EXTRA_HEALTH, -1).takeIf { it != -1 }
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1).takeIf { it != -1 }
            tabletAlerts = battery.alerts(tenths, health)
            tabletBattery = battery.icon(tenths, health, status)
            show(screen.withTablet(tabletAlerts, tabletBattery))
        }
    }

    /** The full view's Controls, whose Commands go up the current link. */
    private val controls = Controls(send = { link.send(it) })

    private val link: Link = Link { event ->
        val heardAt = SystemClock.elapsedRealtime()
        runOnUiThread {
            show(screen.after(event).withTablet(tabletAlerts, tabletBattery))
            controls.after(event, screen)
            (screen as? Screen.Readings)?.let {
                clock.heard(it.generatedAt, heardAt)
                telemetry.heard(it)
            }
            // The new readings may bring another offset or reset time: the next wake follows them.
            if (started) wakes.plan(screen, clock.now(SystemClock.elapsedRealtime()))
        }
    }

    private val ticker = Handler(Looper.getMainLooper())
    private val wakes = Wakes(post = { ticker.postDelayed(tick, it) }, cancel = { ticker.removeCallbacks(tick) }, zone = ZoneId::systemDefault)

    /** Between onStart and onStop, while the ticker runs. */
    private var started = false

    /** Moves the clock, the countdowns and the page turns on with the Host's time, between Snapshots too (see [Wakes]). */
    private val tick: Runnable = object : Runnable {
        override fun run() {
            val now = clock.now(SystemClock.elapsedRealtime())
            now?.let { screen = screen.at(it) }
            wakes.plan(screen, now)
        }
    }

    private val kiosk by lazy { Kiosk(AndroidTablet(this)) }

    @Suppress("DEPRECATION") // OnSystemUiVisibilityChangeListener: 8.1 has nothing newer.
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Every screen paints all of its own pixels, so the theme's window background would be one
        // more full-screen fill a frame that nothing ever shows: on the tablet's GPU that is not free.
        window.setBackgroundDrawable(null)
        show(screen)
        window.decorView.setOnSystemUiVisibilityChangeListener { visibility ->
            if (visibility and View.SYSTEM_UI_FLAG_FULLSCREEN == 0) kiosk.systemBarsShown()
        }
        // The still view keeps its pixels in a hardware layer; the live view on top draws what moves.
        // One layer is enough: the Compose view's own, inside the ComposeView. Layers around it would
        // copy the same 1280x800 pixels again each time a Snapshot changes them.
        val still = ComposeView(this).apply {
            setContent { CompositionLocalProvider(LocalPass provides Pass.STILL) { CockPit(stillScreen, telemetry, controls = controls) } }
        }
        val live = ComposeView(this).apply {
            setContent { CompositionLocalProvider(LocalPass provides Pass.LIVE) { CockPit(screen, telemetry, scrim, controls) } }
        }
        setContentView(FrameLayout(this).apply {
            addView(still)
            addView(live)
        })
        still.post { (still.getChildAt(0) as? View)?.setLayerType(View.LAYER_TYPE_HARDWARE, null) }
    }

    override fun onStart() {
        super.onStart()
        link.start()
        started = true
        ticker.post(tick)
        registerReceiver(batteryWatch, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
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
        started = false
        ticker.removeCallbacks(tick)
        unregisterReceiver(batteryWatch)
        show(Screen.LinkLost)
        super.onStop()
    }

    // Only the full view's Controls take touch; every other touch, swipe and key ends here, unhandled.
    override fun dispatchTouchEvent(event: MotionEvent) = if (screen.view == dev.cptdawn.cockpit.View.FULL) super.dispatchTouchEvent(event) else true

    override fun dispatchGenericMotionEvent(event: MotionEvent) = true

    override fun dispatchTrackballEvent(event: MotionEvent) = true

    override fun onKeyDown(keyCode: Int, event: KeyEvent) = true

    override fun onKeyUp(keyCode: Int, event: KeyEvent) = true

    override fun onKeyLongPress(keyCode: Int, event: KeyEvent) = true

    private companion object {
        /** Android's default backlight setting, for a tablet that reports none. */
        const val DEFAULT_BRIGHTNESS = 102
    }
}
