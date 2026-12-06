package dev.cptdawn.cockpit

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter

/** The device admin `bun run provision` names as the tablet's device owner. */
class AdminReceiver : DeviceAdminReceiver()

/** DevicePolicy on the tablet: DevicePolicyManager acting for the CockPit's AdminReceiver. */
class AndroidDevicePolicy(private val context: Context) : DevicePolicy {
    private val dpm = context.getSystemService(DevicePolicyManager::class.java)
    private val admin = ComponentName(context, AdminReceiver::class.java)

    override val isDeviceOwner: Boolean
        get() = dpm.isDeviceOwnerApp(context.packageName)

    override fun allowLockTask(packages: List<String>) = dpm.setLockTaskPackages(admin, packages.toTypedArray())

    override fun makeHome(activity: String) {
        val home = IntentFilter(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        dpm.addPersistentPreferredActivity(admin, home, ComponentName(context.packageName, activity))
    }

    override fun disableKeyguard() {
        dpm.setKeyguardDisabled(admin, true)
    }

    override fun disableStatusBar() {
        dpm.setStatusBarDisabled(admin, true)
    }

    override fun putGlobal(name: String, value: String) = dpm.setGlobalSetting(admin, name, value)
}
