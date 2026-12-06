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
        assertEquals(Tone.WARN, heat.tone(96f))
        assertEquals(Tone.CRITICAL, heat.tone(100f))
        assertEquals(Tone.OK, Thresholds(cpuWarnCelsius = 97.0, cpuCriticalCelsius = 99.0).cpuHeat().tone(96f))
    }

    @Test
    fun theGpuGaugeTurnsAtTheHostsThresholds() {
        val heat = Thresholds(gpuWarnCelsius = 70.0, gpuCriticalCelsius = 75.0).gpuHeat()
        assertEquals(Tone.WARN, heat.tone(72f))
        assertEquals(Tone.CRITICAL, heat.tone(76f))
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
}
