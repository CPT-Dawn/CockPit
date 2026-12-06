package dev.cptdawn.cockpit

import java.io.File
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test

class TelemetryTest {
    private val start = Instant.parse("2026-12-06T18:00:00Z")
    private val contract = File(System.getProperty("cockpit.contract") ?: "../../contract")

    private fun readings(path: String) =
        Screen.LinkLost.after(LinkEvent.Line(File(contract, "examples/$path").readText())) as Screen.Readings

    @Test
    fun aHistoryKeepsAboutTheLastTenMinutesAndDropsOlderSamples() {
        val history = History()
        for (second in 0L..900L) history.add(start.plusSeconds(second), second.toDouble())
        // 15 minutes heard once a second: only the samples of the last 10 minutes stay, oldest first.
        assertEquals(601, history.size)
        assertEquals(start.plusSeconds(300), history.timeAt(0))
        assertEquals(300f, history.valueAt(0))
        assertEquals(start.plusSeconds(900), history.timeAt(history.size - 1))
        assertEquals(900f, history.valueAt(history.size - 1))
    }

    @Test
    fun eachNewSnapshotSetsWhereEveryInstrumentHeadsWhileTheValuesGlideFromWhereTheyWere() {
        val telemetry = Telemetry()
        val first = readings("v1/full.json")
        telemetry.heard(first)
        assertEquals(0.375f, telemetry.cpu.glide.target)
        assertEquals(listOf(0.625f, 0.12f, 1f, 0f), telemetry.cores.map { it.target })
        assertEquals(71.5f, telemetry.cpuTemperature.glide.target)
        assertEquals(20_752_302_080f / 33_347_502_080f, telemetry.ram.glide.target)
        assertEquals(0.23f, telemetry.gpu.glide.target)
        assertEquals(52f, telemetry.gpuTemperature.glide.target)
        assertEquals(2_147_483_648f / 8_585_740_288f, telemetry.vram.glide.target)
        assertEquals(2_000_000f, telemetry.receive.glide.target)
        assertEquals(300_000f, telemetry.transmit.glide.target)
        assertEquals(1_024_000f, telemetry.read.glide.target)
        assertEquals(2_048_000f, telemetry.write.glide.target)
        assertEquals(listOf("/", "/boot"), telemetry.disks.keys.toList())
        assertEquals(2_048_000f, telemetry.disks.getValue("/").write.glide.target)
        assertEquals("nothing moved before a frame stepped it", 0f, telemetry.cpu.glide.value)

        telemetry.step(1f)
        val settled = telemetry.cpu.glide.value
        assertEquals(0.375f, settled, 0.01f)
        assertEquals("every glide moves with the frames", 71.5f, telemetry.cpuTemperature.glide.value, 2f)
        assertEquals(20_752_302_080f / 33_347_502_080f, telemetry.ram.glide.value, 0.02f)
        assertEquals(0.625f, telemetry.cores[0].value, 0.02f)
        val next = first.copy(generatedAt = first.generatedAt.plusSeconds(1), time = first.time.plusSeconds(1), cpuLoadPercent = 80.0)
        telemetry.heard(next)
        assertEquals(0.8f, telemetry.cpu.glide.target)
        assertEquals(settled, telemetry.cpu.glide.value)
        assertEquals(2, telemetry.cpu.history.size)
    }

    @Test
    fun theClockTickingBetweenSnapshotsAddsNoSample() {
        val telemetry = Telemetry()
        val first = readings("v1/full.json")
        telemetry.heard(first)
        telemetry.heard(first.copy(time = first.time.plusMillis(1_000)))
        assertEquals(1, telemetry.cpu.history.size)
    }
}
