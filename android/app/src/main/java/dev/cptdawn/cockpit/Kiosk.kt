package dev.cptdawn.cockpit

/**
 * The device-owner powers the kiosk needs. On the tablet DevicePolicyManager does the work
 * (see AdminReceiver); `bun run provision` makes the CockPit the device owner once.
 */
interface DevicePolicy {
    val isDeviceOwner: Boolean

    /** Lets these packages pin themselves with no prompt and no way out. */
    fun allowLockTask(packages: List<String>)

    /** Makes this activity the home screen, so Home and every boot land on it. */
    fun makeHome(activity: String)

    fun disableKeyguard()

    fun disableStatusBar()

    fun putGlobal(name: String, value: String)
}

/** The tablet is only ever the CockPit: pinned, home, no system UI, awake while plugged in. */
object Kiosk {
    const val PACKAGE = "dev.cptdawn.cockpit"
    const val ACTIVITY = "$PACKAGE.MainActivity"

    // Settings.Global.STAY_ON_WHILE_PLUGGED_IN, and BatteryManager's AC | USB | wireless.
    private const val STAY_ON_WHILE_PLUGGED_IN = "stay_on_while_plugged_in"
    private const val ANY_PLUG = "7"

    /** Applies the kiosk policy; true when the CockPit may now pin itself in lock-task mode. */
    fun lockDown(policy: DevicePolicy): Boolean {
        // On a phone that is not provisioned (a dev device) the CockPit is a plain app.
        if (!policy.isDeviceOwner) return false
        policy.allowLockTask(listOf(PACKAGE))
        policy.makeHome(ACTIVITY)
        policy.disableKeyguard()
        policy.disableStatusBar()
        policy.putGlobal(STAY_ON_WHILE_PLUGGED_IN, ANY_PLUG)
        return true
    }
}
