package dev.cptdawn.cockpit

import android.os.BatteryManager
import org.junit.Assert.assertEquals
import org.junit.Test

/** The tablet's battery, as Android reports it, calls out when it runs hot or is in poor health. */
class BatteryTest {
    private fun Battery.at(celsius: Double, health: Int = BatteryManager.BATTERY_HEALTH_GOOD) =
        alerts(tenthsCelsius = Math.round(celsius * 10).toInt(), health = health).map { it.tone to it.text }

    @Test
    fun aBatteryAbove45DegreesWarnsAndClearsOnceBackAt45() {
        val battery = Battery()
        assertEquals(emptyList<Pair<Tone, String>>(), battery.at(45.0))
        assertEquals(listOf(Tone.WARN to "Tablet battery 45.3 °C"), battery.at(45.3))
        assertEquals(listOf(Tone.WARN to "Tablet battery 46.0 °C"), battery.at(46.0))
        assertEquals(emptyList<Pair<Tone, String>>(), battery.at(44.0))
        assertEquals(emptyList<Pair<Tone, String>>(), battery.at(45.0))
    }

    @Test
    fun aBatteryInPoorHealthIsCritical() {
        val poor = mapOf(
            BatteryManager.BATTERY_HEALTH_OVERHEAT to "Tablet battery overheating",
            BatteryManager.BATTERY_HEALTH_DEAD to "Tablet battery dead",
            BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE to "Tablet battery over voltage",
            BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE to "Tablet battery failing",
            BatteryManager.BATTERY_HEALTH_COLD to "Tablet battery too cold",
        )
        for ((health, text) in poor) {
            assertEquals(listOf(Tone.CRITICAL to text), Battery().at(30.0, health))
        }
        // Good, or a health Android cannot tell, is no alert.
        assertEquals(emptyList<Pair<Tone, String>>(), Battery().at(30.0, BatteryManager.BATTERY_HEALTH_GOOD))
        assertEquals(emptyList<Pair<Tone, String>>(), Battery().at(30.0, BatteryManager.BATTERY_HEALTH_UNKNOWN))
    }

    @Test
    fun aHotBatteryInPoorHealthCallsOutBothCriticalFirst() {
        assertEquals(
            listOf(Tone.CRITICAL to "Tablet battery overheating", Tone.WARN to "Tablet battery 51.0 °C"),
            Battery().at(51.0, BatteryManager.BATTERY_HEALTH_OVERHEAT),
        )
    }

    @Test
    fun aBatteryThatReportsNothingCallsOutNothing() {
        assertEquals(emptyList<Alert>(), Battery().alerts(tenthsCelsius = null, health = null))
    }

    @Test
    fun theIconTakesTheToneOfTheBatterysAlertsAndMarksItWhileItCharges() {
        val battery = Battery()
        val good = BatteryManager.BATTERY_HEALTH_GOOD
        assertEquals(TabletBattery(Tone.OK, charging = false), battery.icon(300, good, BatteryManager.BATTERY_STATUS_DISCHARGING))
        assertEquals(TabletBattery(Tone.OK, charging = true), battery.icon(300, good, BatteryManager.BATTERY_STATUS_CHARGING))
        // Full on its cable keeps the mark, so a loose cable still shows when it goes.
        assertEquals(TabletBattery(Tone.OK, charging = true), battery.icon(300, good, BatteryManager.BATTERY_STATUS_FULL))
        // On a cable that does not charge it, no mark.
        assertEquals(TabletBattery(Tone.OK, charging = false), battery.icon(300, good, BatteryManager.BATTERY_STATUS_NOT_CHARGING))
        // Warm past 45 °C: amber, as its Alert warns.
        assertEquals(TabletBattery(Tone.WARN, charging = true), battery.icon(460, good, BatteryManager.BATTERY_STATUS_CHARGING))
        // Hot or unhealthy: red, as its Alert is critical, even while warm too.
        assertEquals(TabletBattery(Tone.CRITICAL, charging = false), battery.icon(480, BatteryManager.BATTERY_HEALTH_OVERHEAT, BatteryManager.BATTERY_STATUS_DISCHARGING))
        assertEquals(TabletBattery(Tone.CRITICAL, charging = true), battery.icon(300, BatteryManager.BATTERY_HEALTH_DEAD, BatteryManager.BATTERY_STATUS_CHARGING))
        // Nothing reported yet: fine, and no mark.
        assertEquals(TabletBattery(Tone.OK, charging = false), battery.icon(null, null, null))
    }
}
