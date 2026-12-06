package dev.cptdawn.cockpit

import android.os.BatteryManager
import org.junit.Assert.assertEquals
import org.junit.Test

/** The tablet's battery, as Android reports it, calls out when it runs hot or is in poor health. */
class BatteryTest {
    private fun Battery.at(celsius: Double, health: Int = BatteryManager.BATTERY_HEALTH_GOOD) =
        alerts(tenthsCelsius = Math.round(celsius * 10).toInt(), health = health).map { it.tone to it.text }

    @Test
    fun aBatteryAbove45DegreesWarnsAndEasesOnly2DegreesBelow() {
        val battery = Battery()
        assertEquals(emptyList<Pair<Tone, String>>(), battery.at(45.0))
        assertEquals(listOf(Tone.WARN to "Tablet battery 45.3 °C"), battery.at(45.3))
        // Hovering at the line keeps the alert: no flicker.
        assertEquals(listOf(Tone.WARN to "Tablet battery 43.5 °C"), battery.at(43.5))
        assertEquals(emptyList<Pair<Tone, String>>(), battery.at(43.0))
        assertEquals(emptyList<Pair<Tone, String>>(), battery.at(44.9))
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
}
