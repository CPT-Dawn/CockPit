package dev.cptdawn.cockpit.prototype

import dev.cptdawn.cockpit.LinkEvent
import dev.cptdawn.cockpit.Screen
import dev.cptdawn.cockpit.after
import java.io.File
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FakeFeedTest {
    private val contract = File(System.getProperty("cockpit.contract") ?: "../../contract")
    private val now = Instant.parse("2026-12-06T18:00:01.250Z")

    @Test
    fun theFirstSampleCarriesTheContractExamplesCpuAndRam() {
        val example = Screen.LinkLost.after(LinkEvent.Line(File(contract, "examples/v1/full.json").readText())) as Screen.Readings

        val sample = FakeFeed.sample(tick = 0, now = now)

        assertEquals(example.cpuLoadPercent!!, sample.cpuLoadPercent, 0.0)
        assertEquals(example.ram, sample.ram)
    }

    @Test
    fun theBarFeedCarriesEveryGlanceTheSpecNamesWithItsSection() {
        val feed = FakeFeed.sample(tick = 0, now = now).feed
        val ids = listOf("claude", "codex", "agy", "factory", "lab", "ci")

        assertEquals(ids, feed.glance.map { it.id })
        assertEquals(ids, feed.sections.map { it.id })
        val resets = feed.sections.flatMap { it.rows }.filterIsInstance<Row.Meter>().mapNotNull { it.until }
        assertTrue("usage windows need reset times to count down", resets.isNotEmpty() && resets.all { it.isAfter(now) })
    }

    @Test
    fun theAlertExamplesMatchTheReadingsAtTheSpecsThresholds() {
        val sample = FakeFeed.sample(tick = 0, now = now)
        val bySource = sample.alerts.associateBy { it.source }

        assertTrue(sample.cpuTempC >= 90 && sample.cpuTempC < 95)
        assertEquals(Tone.WARN, bySource.getValue("cpu").tone)
        assertTrue(sample.disks.any { it.usedFraction > 0.9 })
        assertEquals(Tone.WARN, bySource.getValue("disk").tone)
        val critical = sample.feed.glance.single { it.tone == Tone.CRITICAL }
        assertEquals(Tone.CRITICAL, bySource.getValue(critical.id).tone)
        assertEquals(Tone.WARN, bySource.getValue("tablet").tone)
    }

    @Test
    fun readingsDriftButStayInRangeWithTenMinutesOfHistory() {
        val first = FakeFeed.sample(tick = 0, now = now)
        val later = FakeFeed.sample(tick = 5, now = now.plusSeconds(5))

        assertNotEquals(first.cpuLoadPercent, later.cpuLoadPercent, 0.0)
        for (tick in 0L until 900L) {
            val sample = FakeFeed.sample(tick, now.plusSeconds(tick))
            assertTrue(sample.coreLoadPercent.all { it in 0.0..100.0 })
            assertTrue(sample.cpuLoadPercent in 0.0..100.0)
            assertTrue(sample.ram.usedBytes + sample.ram.availableBytes <= sample.ram.totalBytes)
        }
        assertEquals(600, later.cpuHistory.size)
        assertEquals(later.cpuLoadPercent, later.cpuHistory.last(), 0.0)
    }
}
