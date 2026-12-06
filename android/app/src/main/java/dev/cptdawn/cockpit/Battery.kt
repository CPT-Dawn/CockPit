package dev.cptdawn.cockpit

import android.os.BatteryManager

/** Above this many tenths of a degree the tablet's battery runs hot; the spec sets 45 °C. */
private const val HOT_TENTHS = 450

/** How far, in tenths, a hot battery must cool below [HOT_TENTHS] to ease: 2 °C, as the panel's tones. */
private const val COOLING_TENTHS = 20

/**
 * The tablet's own battery, as Android's sticky ACTION_BATTERY_CHANGED reports it. It calls
 * out a battery above 45 °C as a warning, and one in poor health as critical. The tablet is
 * charged all day and night, so both are worth a glance from across the desk.
 */
class Battery {
    private var hot = false

    /**
     * The battery's alerts, critical first, from its temperature in [tenthsCelsius] (453 is
     * 45.3 °C) and its BatteryManager [health]; null where Android reported none.
     */
    fun alerts(tenthsCelsius: Int?, health: Int?): List<Alert> {
        hot = tenthsCelsius != null && (tenthsCelsius > HOT_TENTHS || (hot && tenthsCelsius > HOT_TENTHS - COOLING_TENTHS))
        val poor = when (health) {
            BatteryManager.BATTERY_HEALTH_OVERHEAT -> "overheating"
            BatteryManager.BATTERY_HEALTH_DEAD -> "dead"
            BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "over voltage"
            BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE -> "failing"
            BatteryManager.BATTERY_HEALTH_COLD -> "too cold"
            // Good, unknown, or a value from a later Android.
            else -> null
        }
        return listOfNotNull(
            poor?.let { Alert(Tone.CRITICAL, "Tablet battery $it", "tablet:battery-health") },
            tenthsCelsius?.takeIf { hot }?.let { Alert(Tone.WARN, "Tablet battery ${it / 10}.${it % 10} °C", "tablet:battery-heat") },
        )
    }
}
