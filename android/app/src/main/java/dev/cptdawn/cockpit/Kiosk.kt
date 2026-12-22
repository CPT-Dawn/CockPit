package dev.cptdawn.cockpit

/**
 * The tablet as the kiosk needs it: device-owner powers, lock task and the system UI.
 * AndroidTablet is the real one; `bun run provision` makes the CockPit the device owner once.
 */
interface Tablet {
    val isDeviceOwner: Boolean

    /** In lock-task mode now. */
    val isPinned: Boolean

    /** Lets these packages pin themselves with no prompt and no way out. */
    fun allowLockTask(packages: List<String>)

    /** Makes this activity the home screen, so Home and every boot land on it. */
    fun makeHome(activity: String)

    fun disableKeyguard()

    fun disableStatusBar()

    fun putGlobal(name: String, value: String)

    /** Enters lock-task mode. */
    fun pin()

    /** Keeps the screen on, or lets it go off by itself after the tablet's screen timeout. */
    fun keepAwake(awake: Boolean)

    /** Switches the screen on. */
    fun wake()

    fun hideSystemBars()

    /** Closes the power menu, a pulled-down status bar and other system dialogs. */
    fun closeSystemDialogs()
}

/**
 * The tablet is only ever the CockPit: pinned, home, no system UI, its screen on while the PC is.
 * On a device that is not provisioned (a dev phone) it is a plain full-screen app.
 */
class Kiosk(private val tablet: Tablet) {
    /** The activity came to the front. Ownership is read each time: provision may land while it runs. */
    fun resumed() {
        tablet.hideSystemBars()
        if (!tablet.isDeviceOwner) return
        tablet.allowLockTask(listOf(PACKAGE))
        tablet.makeHome(ACTIVITY)
        tablet.disableKeyguard()
        tablet.disableStatusBar()
        // The PC decides that, not the cable: a port can give power while the PC is off (see [shows]).
        tablet.putGlobal(STAY_ON_WHILE_PLUGGED_IN, NEVER)
        if (!tablet.isPinned) tablet.pin()
    }

    /** The view last shown; null before the first. */
    private var view: View? = null

    /**
     * The CockPit shows [next] from now on. Black means there is no PC, so the screen may go off; the first
     * view after it switches the screen on. In between the screen is let be, so a press of the power button holds.
     */
    fun shows(next: View) {
        val before = view
        if (next == before) return
        view = next
        tablet.keepAwake(next != View.BLACK)
        if (before == View.BLACK) tablet.wake()
    }

    /** Android 8.1 lets an edge swipe show the bars for a moment; they go again at once. */
    fun systemBarsShown() = tablet.hideSystemBars()

    /** Losing focus while pinned means system UI came up over the CockPit: close it. */
    fun focusChanged(hasFocus: Boolean) {
        if (hasFocus) {
            tablet.hideSystemBars()
        } else if (tablet.isDeviceOwner) {
            tablet.closeSystemDialogs()
        }
    }

    companion object {
        const val PACKAGE = "dev.cptdawn.cockpit"
        const val ACTIVITY = "$PACKAGE.MainActivity"

        // Settings.Global.STAY_ON_WHILE_PLUGGED_IN, and no kind of plug.
        private const val STAY_ON_WHILE_PLUGGED_IN = "stay_on_while_plugged_in"
        private const val NEVER = "0"
    }
}
