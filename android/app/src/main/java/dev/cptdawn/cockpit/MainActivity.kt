package dev.cptdawn.cockpit

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.hardware.SensorManager
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.SparseArray
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ComposeView
import dev.cptdawn.cockpit.panel.DESIGN_HEIGHT
import dev.cptdawn.cockpit.panel.DESIGN_WIDTH
import dev.cptdawn.cockpit.stage.LocalStage
import dev.cptdawn.cockpit.stage.Stage
import dev.cptdawn.cockpit.stage.StageView
import java.time.ZoneId

/**
 * Shows the CockPit. The link runs while the activity is visible and keeps no state of its own.
 * As device owner it pins itself in lock-task mode (Kiosk). Only the full view takes touch, for its
 * Controls (ADR 0002); Standby and the black screen swallow every touch, and every key is
 * swallowed; the power button never reaches an app.
 */
class MainActivity : ComponentActivity() {
    /** The latest Screen, which the link and the ticker move on; [shown] once [change] lets it show. */
    private var screen: Screen = Screen.LinkLost
        set(value) {
            field = value
            change.show(value)
        }

    /** What the window shows. */
    private var shown by mutableStateOf<Screen>(Screen.LinkLost)

    /** What the drawing thread draws under the window: the views hand it their light and motion. */
    private val stage = Stage()

    private val surface by lazy { StageView(this, stage, telemetry) }

    /** The window's text and touch, over the stage. */
    private val panel by lazy { ComposeView(this) }

    /** Black over the whole window and the stage under it: it hides each change of view (see [ViewChange]). */
    private val veil by lazy { View(this).apply { setBackgroundColor(Color.BLACK) } }

    private val change = ViewChange(
        present = ::present,
        fall = { down ->
            veil.animate().cancel()
            veil.animate().alpha(1f).setStartDelay(0).setDuration(((1f - veil.alpha) * FALL_MILLIS).toLong())
                .setInterpolator(AccelerateInterpolator()).withEndAction(down).start()
        },
        drop = {
            veil.animate().cancel()
            veil.alpha = 1f
        },
        rise = ::rise,
    )

    /**
     * Lifts the veil off the new view. The stage lights up first, from the star outward; the words
     * come up in its light. A few frames' wait lets Compose lay the view out behind the veil.
     */
    private fun rise() {
        surface.show(shown.view)
        panel.animate().cancel()
        panel.alpha = 0f
        veil.animate().alpha(0f).setStartDelay(LAYOUT_MILLIS).setDuration(RISE_MILLIS).setInterpolator(DecelerateInterpolator()).start()
        panel.animate().alpha(1f).setStartDelay(WORDS_MILLIS).setDuration(RISE_MILLIS).setInterpolator(DecelerateInterpolator()).withLayer().start()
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
     * Shows [next]: at the PC's backlight when its Snapshot carries one, else at
     * the tablet's own; dimmed for Standby, and to the minimum when black.
     */
    private fun present(next: Screen) {
        shown = next
        // A view with no sky of its own has nothing for the stage to draw.
        if (next.view != dev.cptdawn.cockpit.View.FULL && next.view != dev.cptdawn.cockpit.View.STANDBY) surface.show(next.view)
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
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1).takeIf { it >= 0 }?.let { it * 100 / scale }
            tabletAlerts = battery.alerts(tenths, health, level)
            tabletBattery = battery.icon(tenths, health, status, level)
            stage.saving = battery.saves(level)
            screen = screen.withTablet(tabletAlerts, tabletBattery)
        }
    }

    /** The full view's Controls, whose Commands go up the current link. */
    private val controls = Controls(send = { link.send(it) })

    private val sensors by lazy { getSystemService(SensorManager::class.java) }
    private val feel = Feel(rotation = { panel.display?.rotation ?: Surface.ROTATION_0 }, felt = stage::feel)

    private val link: Link = Link { event ->
        // The music goes straight to the stage: thirty a second would only keep the UI thread from its work.
        if (event is LinkEvent.Line && Pulse.marks(event.text)) {
            Pulse.of(event.text)?.let(stage::hear)
            return@Link
        }
        val heardAt = SystemClock.elapsedRealtime()
        runOnUiThread {
            screen = screen.after(event).withTablet(tabletAlerts, tabletBattery)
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
        // The stage lies under the window and shows through wherever the window draws nothing.
        window.setBackgroundDrawable(null)
        change.show(screen)
        window.decorView.setOnSystemUiVisibilityChangeListener { visibility ->
            if (visibility and View.SYSTEM_UI_FLAG_FULLSCREEN == 0) kiosk.systemBarsShown()
        }
        panel.setContent { CompositionLocalProvider(LocalStage provides stage) { CockPit(shown, telemetry, scrim, controls) } }
        setContentView(FrameLayout(this).apply {
            addView(surface)
            addView(panel)
            addView(veil)
        })
    }

    override fun onPause() {
        feel.stop(sensors)
        surface.onPause()
        super.onPause()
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
        surface.onResume()
        feel.start(sensors)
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
        // Nobody sees it go, so it goes at once: a fall would wait for frames a stopped window never draws.
        screen = Screen.LinkLost
        change.cut(screen)
        super.onStop()
    }

    // Only the full view's Controls take touch; every other touch, swipe and key ends here, unhandled.
    // A view still behind the veil, or rising out of it, takes no touch either.
    // A touch anywhere on the full view sends a ripple out over the stage, and a finger drawn across it stirs
    // the sky's gas, whether or not a Control takes it.
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (shown.view != dev.cptdawn.cockpit.View.FULL || change.falling || veil.alpha != 0f) {
            fingers.clear()
            stage.finger = null
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = event.actionIndex
                val x = designX(event.getX(i))
                val y = designY(event.getY(i))
                fingers.put(event.getPointerId(i), floatArrayOf(x, y))
                stage.touched(x, y)
            }
            MotionEvent.ACTION_MOVE -> for (i in 0 until event.pointerCount) {
                val was = fingers.get(event.getPointerId(i)) ?: continue
                val x = designX(event.getX(i))
                val y = designY(event.getY(i))
                val seconds = (event.eventTime - fingersAt) / 1000f
                if (x != was[0] || y != was[1]) stage.stroked(was[0], was[1], x, y, seconds.coerceIn(.008f, .1f))
                was[0] = x
                was[1] = y
            }
            MotionEvent.ACTION_POINTER_UP -> fingers.remove(event.getPointerId(event.actionIndex))
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> fingers.clear()
        }
        fingersAt = event.eventTime
        stage.finger = if (fingers.size() == 0) null else fingers.valueAt(0).let { Offset(it[0], it[1]) }
        return super.dispatchTouchEvent(event)
    }

    /** Where each finger on the glass was last, and when any of them last moved. */
    private val fingers = SparseArray<FloatArray>()
    private var fingersAt = 0L

    private fun designX(x: Float) = x * DESIGN_WIDTH / panel.width

    private fun designY(y: Float) = y * DESIGN_HEIGHT / panel.height

    override fun dispatchGenericMotionEvent(event: MotionEvent) = true

    override fun dispatchTrackballEvent(event: MotionEvent) = true

    override fun onKeyDown(keyCode: Int, event: KeyEvent) = true

    override fun onKeyUp(keyCode: Int, event: KeyEvent) = true

    override fun onKeyLongPress(keyCode: Int, event: KeyEvent) = true

    private companion object {
        /** Android's default backlight setting, for a tablet that reports none. */
        const val DEFAULT_BRIGHTNESS = 102

        /** How long the veil takes to fall over the old view, and to rise off the new one. */
        const val FALL_MILLIS = 220L
        const val RISE_MILLIS = 480L

        /** The wait for a new view's first layout, and for the stage to light before its words show. */
        const val LAYOUT_MILLIS = 80L
        const val WORDS_MILLIS = 520L
    }
}
