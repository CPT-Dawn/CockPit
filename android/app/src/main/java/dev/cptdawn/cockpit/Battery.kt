package dev.cptdawn.cockpit

import android.os.BatteryManager

/** Above this many tenths of a degree the tablet's battery runs hot; the spec sets 45 °C. */
private const val HOT_TENTHS = 450

/** At or under these percentages the tablet's battery runs low, and is about to go dark. */
private const val LOW_PERCENT = 20
private const val EMPTY_PERCENT = 10

/** Under this many percent the stage draws half as often, and from this many on in full again. */
private const val SAVE_PERCENT = 30
private const val SAVED_PERCENT = 45

/**
 * The tablet's own battery, as Android's sticky ACTION_BATTERY_CHANGED reports it. It calls
 * out a battery above 45 °C as a warning, one in poor health as critical, and one running low as
 * a warning, then as critical. The tablet is on its cable all day and night, so each is worth a
 * glance from across the desk: a cable can give less than the screen draws, and Android still says
 * it charges while the level falls, so a low level calls out whatever the cable does. The heat alert
 * clears as soon as the battery is back at 45 °C: a battery warms and cools slowly, and Android
 * reports it only on change, so it does not flicker at the line.
 */
class Battery {
    /**
     * The battery's alerts, critical first, from its temperature in [tenthsCelsius] (453 is
     * 45.3 °C), its BatteryManager [health] and its [level] in percent; null where Android reported none.
     */
    fun alerts(tenthsCelsius: Int?, health: Int?, level: Int? = null): List<Alert> {
        val hot = tenthsCelsius != null && tenthsCelsius > HOT_TENTHS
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
            level?.takeIf { it <= LOW_PERCENT }?.let { Alert(if (it <= EMPTY_PERCENT) Tone.CRITICAL else Tone.WARN, "Tablet battery $it%", "tablet:battery-level") },
            tenthsCelsius?.takeIf { hot }?.let { Alert(Tone.WARN, "Tablet battery ${it / 10}.${it % 10} °C", "tablet:battery-heat") },
        )
    }

    private var saving = false

    /**
     * Whether the CockPit must save charge at [level] percent: a cable gives little more than the
     * full picture takes, so below a line it takes less, until the battery stands well clear of it again.
     */
    fun saves(level: Int?): Boolean {
        if (level != null) saving = level < if (saving) SAVED_PERCENT else SAVE_PERCENT
        return saving
    }

    /**
     * The battery's icon, from the same readings as [alerts] and the BatteryManager [status]: in the
     * tone of its worst Alert, OK with none, as full as its [level], and charging only while Android says it charges. Full,
     * or on a cable that does not charge it (Android's "not charging"), no mark.
     */
    fun icon(tenthsCelsius: Int?, health: Int?, status: Int?, level: Int? = null): TabletBattery {
        val alerts = alerts(tenthsCelsius, health, level)
        val tone = when {
            alerts.any { it.tone == Tone.CRITICAL } -> Tone.CRITICAL
            alerts.isNotEmpty() -> Tone.WARN
            else -> Tone.OK
        }
        return TabletBattery(tone, charging = status == BatteryManager.BATTERY_STATUS_CHARGING, level)
    }
}
