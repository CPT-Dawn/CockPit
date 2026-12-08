package dev.cptdawn.cockpit.panel

import dev.cptdawn.cockpit.Ram
import dev.cptdawn.cockpit.Thresholds
import dev.cptdawn.cockpit.Tone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The gauges turn where the Host's alerts do, by the thresholds the Host sends. */
class GaugeTonesTest {
    @Test
    fun theCpuGaugeTurnsAtTheHostsThresholdsNotFixedOnes() {
        val heat = Thresholds(cpuWarnCelsius = 90.0, cpuCriticalCelsius = 100.0).cpuHeat()
        // 96 °C is critical by the defaults; by this Host it is a warning, as its alert is.
        assertEquals(Tone.WARN, heat.tone(96.0))
        assertEquals(Tone.CRITICAL, heat.tone(100.0))
        assertEquals(Tone.OK, Thresholds(cpuWarnCelsius = 97.0, cpuCriticalCelsius = 99.0).cpuHeat().tone(96.0))
    }

    @Test
    fun theGaugeEasesExactlyAsTheHostsAlertDoesEvenWithThresholdsCloseTogether() {
        // The Host's rule (host/src/alerts.rs heat): critical from the critical line, easing only
        // once 2 °C below it; a warning from the warning line, or while 2 °C of it after any tone.
        val heat = Thresholds(cpuWarnCelsius = 90.0, cpuCriticalCelsius = 91.0).cpuHeat()
        val readings = listOf(88.5, 91.0, 89.5, 89.01, 89.0, 88.01, 88.0, 89.5)
        val expected = listOf(Tone.OK, Tone.CRITICAL, Tone.CRITICAL, Tone.CRITICAL, Tone.WARN, Tone.WARN, Tone.OK, Tone.OK)
        assertEquals(expected, readings.map { heat.tone(it) })
    }

    @Test
    fun theGaugeComparesAtTheHostsPrecision() {
        // 95.000001 °C is not 95 °C: at 95 °C the Host warns, and so does the gauge.
        val heat = Thresholds(cpuWarnCelsius = 90.0, cpuCriticalCelsius = 95.000001).cpuHeat()
        assertEquals(Tone.WARN, heat.tone(95.0))
        assertEquals(Tone.OK, Thresholds(cpuWarnCelsius = 90.000001).cpuHeat().tone(90.0))
    }

    @Test
    fun theGpuGaugeTurnsAtTheHostsThresholds() {
        val heat = Thresholds(gpuWarnCelsius = 70.0, gpuCriticalCelsius = 75.0).gpuHeat()
        assertEquals(Tone.WARN, heat.tone(72.0))
        assertEquals(Tone.CRITICAL, heat.tone(76.0))
    }

    @Test
    fun ramIsShortBelowTheHostsThresholdInGib() {
        val gib = 1_073_741_824L
        val ram = { available: Long -> Ram(32 * gib, 32 * gib - available, available) }
        // 1.9 GB (decimal) free is still more than 1.75 GiB.
        assertFalse(Thresholds(ramAvailableBelowGib = 1.75).ramTight(ram(1_900_000_000)))
        assertTrue(Thresholds(ramAvailableBelowGib = 4.0).ramTight(ram(3 * gib)))
        assertFalse(Thresholds().ramTight(ram(2 * gib)))
        assertTrue(Thresholds().ramTight(ram(2 * gib - 1)))
        assertFalse(Thresholds().ramTight(null))
    }

    @Test
    fun aHarnessMetersBarStaysCalmWhileOnlyItsPercentageTurns() {
        for (section in listOf("harnesses", "claude", "codex", "agy")) {
            assertEquals(Tone.OK, meterBarTone(section, Tone.CRITICAL))
            assertEquals(Tone.OK, meterBarTone(section, Tone.WARN))
        }
        // The percentage is the row's own tone, drawn as the row says.
        assertEquals(Tone.OK, meterBarTone("claude", Tone.OK))
    }

    @Test
    fun anyOtherSectionsMeterStillTurnsItsBar() {
        assertEquals(Tone.CRITICAL, meterBarTone("lab", Tone.CRITICAL))
        assertEquals(Tone.WARN, meterBarTone("ci", Tone.WARN))
        assertEquals(Tone.CRITICAL, meterBarTone("leads", Tone.CRITICAL))
    }
}
