package dev.cptdawn.cockpit

import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.view.View
import android.view.WindowManager

/** Tablet on Android 8.1: DevicePolicyManager acting for AdminReceiver, and the activity's window. */
class AndroidTablet(private val activity: Activity) : Tablet {
    private val dpm = activity.getSystemService(DevicePolicyManager::class.java)
    private val activities = activity.getSystemService(ActivityManager::class.java)
    private val admin = ComponentName(activity, AdminReceiver::class.java)

    override val isDeviceOwner: Boolean
        get() = dpm.isDeviceOwnerApp(activity.packageName)

    override val isPinned: Boolean
        get() = activities.lockTaskModeState != ActivityManager.LOCK_TASK_MODE_NONE

    override fun allowLockTask(packages: List<String>) = dpm.setLockTaskPackages(admin, packages.toTypedArray())

    override fun makeHome(activity: String) {
        val home = IntentFilter(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        dpm.addPersistentPreferredActivity(admin, home, ComponentName(this.activity.packageName, activity))
    }

    override fun disableKeyguard() {
        dpm.setKeyguardDisabled(admin, true)
    }

    override fun disableStatusBar() {
        dpm.setStatusBarDisabled(admin, true)
    }

    override fun putGlobal(name: String, value: String) = dpm.setGlobalSetting(admin, name, value)

    override fun pin() = activity.startLockTask()

    override fun keepAwake(awake: Boolean) = with(activity.window) {
        if (awake) addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    /**
     * A wake lock that switches the screen on as it is taken: the activity is stopped then, so its window cannot.
     * It holds the screen until the window is back and holds it itself.
     */
    @Suppress("DEPRECATION")
    override fun wake() = activity.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "cockpit:wake")
        .acquire(WAKE_MILLIS)

    /**
     * Plain immersive rather than sticky: an edge swipe clears the flags, which tells the
     * activity (Kiosk.systemBarsShown) to hide the bars again at once. 8.1 predates
     * WindowInsetsController, so the flags are the way.
     *
     * So an edge swipe can show the bars for a moment before they hide again. No app without root
     * can stop that on 8.1; the owner accepted it on #1 (decided on #3), since the CockPit is never
     * touched.
     */
    @Suppress("DEPRECATION")
    override fun hideSystemBars() {
        activity.window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE or
            View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
    }

    // Any app may send it up to Android 11; the permission lint asks for arrived in 12. The tablet runs 8.1.
    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    override fun closeSystemDialogs() = activity.sendBroadcast(Intent(Intent.ACTION_CLOSE_SYSTEM_DIALOGS))

    private companion object {
        /** Longer than the tablet takes to bring its window back. */
        const val WAKE_MILLIS = 5_000L
    }
}
