package dev.cptdawn.cockpit

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Brings the CockPit up after a reboot. As home it comes up anyway; this is the insurance.
 * Android sends BOOT_COMPLETED only to an app launched once since install, which deploy does.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
