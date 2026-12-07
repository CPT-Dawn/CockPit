package dev.cptdawn.cockpit

import java.io.File
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TelemetryTest {
    private val start = Instant.parse("2026-12-06T18:00:00Z")
    private val contract = File(System.getProperty("cockpit.contract") ?: "../../contract")

    private fun readings(path: String) =
        Screen.LinkLost.after(LinkEvent.Line(File(contract, "examples/$path").readText())) as Screen.Readings

    /** Steps the telemetry by [seconds] of frames at 60 Hz, as the panel's frame clock does. */
    private fun Telemetry.run(seconds: Float) {
        var left = seconds
        while (left > 1e-6f) {
            val frame = minOf(1f / 60, left)
            step(frame)
            left -= frame
        }
    }
    @Test
    fun beforeTwoSnapshotsHaveShownAGapItAssumesTheHostsTwoSecondCadence() {
        assertEquals(2f, Telemetry().cadence)
    }

    @Test
    fun aChangedReadingEasesOverTheGapBetweenSnapshotsMeasuredFromThem() {
        val telemetry = Telemetry()
        val first = readings("v1/full.json").copy(cpuLoadPercent = 20.0)
        // Snapshots two seconds apart on the Host's clock: the gap the instruments glide over.
        fun at(seconds: Long, load: Double) = first.copy(generatedAt = first.generatedAt.plusSeconds(seconds), time = first.time.plusSeconds(seconds), cpuLoadPercent = load)
        telemetry.heard(first)
        telemetry.run(2f)
        telemetry.heard(at(2, 20.0))
        telemetry.run(2f)
        assertEquals("settled before the change", 0.2f, telemetry.cpu.glide.value, 1e-4f)

        telemetry.heard(at(4, 80.0))
        telemetry.run(1f)
        val half = telemetry.cpu.glide.value
        assertTrue("part-way at half the gap: $half", half in 0.3f..0.7f)
        telemetry.run(1f)
        assertEquals("settled by the gap's end", 0.8f, telemetry.cpu.glide.value, 1e-4f)
        assertEquals(0f, telemetry.cpu.glide.velocity, 1e-4f)

        // At one Snapshot a second the same change takes a second.
        val fast = Telemetry()
        fast.heard(first)
        fast.run(1f)
        fast.heard(at(1, 20.0))
        fast.run(1f)
        fast.heard(at(2, 80.0))
        fast.run(0.5f)
        assertTrue("part-way at half the gap: ${fast.cpu.glide.value}", fast.cpu.glide.value in 0.3f..0.7f)
        fast.run(0.5f)
        assertEquals(0.8f, fast.cpu.glide.value, 1e-4f)
    }

    @Test
    fun aSteadySlowCadenceIsGlidedOverWhole() {
        // Hosts that send a Snapshot every five or every twelve seconds: the glides take all of it.
        for (gap in listOf(5L, 12L)) {
            val telemetry = Telemetry()
            val first = readings("v1/full.json").copy(cpuLoadPercent = 20.0)
            fun at(seconds: Long, load: Double) = first.copy(generatedAt = first.generatedAt.plusSeconds(seconds), time = first.time.plusSeconds(seconds), cpuLoadPercent = load)
            for (t in 0L until 4 * gap step gap) {
                telemetry.heard(at(t, 20.0))
                telemetry.run(gap.toFloat())
            }
            telemetry.heard(at(4 * gap, 80.0))
            telemetry.run(gap / 2f)
            assertTrue("$gap s: part-way at half the gap: ${telemetry.cpu.glide.value}", telemetry.cpu.glide.value in 0.3f..0.7f)
            telemetry.run(gap / 2f)
            assertEquals(0.8f, telemetry.cpu.glide.value, 1e-4f)
        }
    }

    @Test
    fun usedBytesGlideOnTheirOwnSoACapacityLeftOutCannotZeroThem() {
        val telemetry = Telemetry()
        val first = readings("v1/full.json")
        telemetry.heard(first)
        val gpu = first.gpu!!
        telemetry.heard(first.copy(generatedAt = first.generatedAt.plusSeconds(1), gpu = gpu.copy(vramTotalBytes = null), ram = first.ram))
        assertEquals(gpu.vramUsedBytes!!.toFloat(), telemetry.vramUsed.glide.target)
        assertEquals(first.ram!!.usedBytes.toFloat(), telemetry.ramUsed.glide.target)
    }

    @Test
    fun everyInstrumentSettlesWithinTheGapEvenWhenOneSnapshotIsLate() {
        val telemetry = Telemetry()
        val first = readings("v1/full.json")
        fun at(seconds: Long, scale: Double) = first.copy(
            generatedAt = first.generatedAt.plusSeconds(seconds), time = first.time.plusSeconds(seconds),
            cpuLoadPercent = 50 * scale, coreLoadPercent = first.coreLoadPercent?.map { it * scale }, cpuTemperatureCelsius = 60 * scale,
            network = Network(1e6 * scale, 2e6 * scale), disks = first.disks?.map { it.copy(readBytesPerSecond = 3e6 * scale) },
        )
        var t = 0L
        for (gap in listOf(2L, 2L, 7L, 2L)) {
            t += gap
            telemetry.heard(at(t, 1.0 + t % 3))
            telemetry.run(gap.toFloat())
        }
        // The late one (7 s) does not stretch the next glide: it still settles within 2 s.
        telemetry.heard(at(t + 2, 0.5))
        telemetry.run(2f)
        val glides = listOf(telemetry.cpu.glide, telemetry.cpuTemperature.glide, telemetry.receive.glide, telemetry.transmit.glide, telemetry.read.glide) + telemetry.cores
        assertEquals(emptyList<Float>(), glides.filter { it.value != it.target }.map { it.value })
    }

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
        assertEquals("nothing moved before a frame stepped it", 0f, telemetry.cpu.glide.value)

        // Before a second Snapshot, a glide takes the Host's default 2 s cadence.
        telemetry.step(2f)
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
    fun aLongQuietGapIsNotTheCadenceTheFirstActiveSnapshotAfterItGlidesOverAboutOneBeat() {
        val active = readings("v1/full.json").copy(cpuLoadPercent = 20.0)
        fun at(seconds: Long, load: Double, presence: Presence = Presence.ACTIVE) =
            active.copy(generatedAt = active.generatedAt.plusSeconds(seconds), time = active.time.plusSeconds(seconds), cpuLoadPercent = load, presence = presence)

        // Locked on start, then five quiet minutes before the PC is in use again.
        val locked = Telemetry()
        locked.heard(at(0, 20.0, Presence.LOCKED))
        locked.run(2f)
        locked.heard(at(300, 80.0))
        assertEquals("a Standby stretch is no beat", 2f, locked.cadence)
        locked.run(2f)
        assertEquals("settled within about one beat", 0.8f, locked.cpu.glide.value, 1e-3f)

        // In use at 1 s, then a sleep of an hour between two Snapshots in use.
        val slept = Telemetry()
        for (s in 0L..3L) {
            slept.heard(at(s, 20.0))
            slept.run(1f)
        }
        slept.heard(at(3_603, 80.0))
        assertEquals("a sleep is no beat", 1f, slept.cadence)
        slept.run(1f)
        assertEquals(0.8f, slept.cpu.glide.value, 1e-3f)

        // Standby's news, minutes apart or seconds, never sets the pace either.
        val standby = Telemetry()
        standby.heard(at(0, 20.0))
        standby.heard(at(5, 20.0, Presence.IDLE))
        standby.heard(at(10, 20.0, Presence.IDLE))
        standby.heard(at(15, 20.0, Presence.IDLE))
        assertEquals(2f, standby.cadence)
    }

    @Test
    fun theClockTickingBetweenSnapshotsAddsNoSample() {
        val telemetry = Telemetry()
        val first = readings("v1/full.json")
        telemetry.heard(first)
        telemetry.heard(first.copy(time = first.time.plusMillis(1_000)))
        assertEquals(1, telemetry.cpu.history.size)
    }

    @Test
    fun aHistoryHeardTwiceASecondStillKeepsTenMinutes() {
        val history = History()
        for (half in 0L..2_400L) history.add(start.plusMillis(half * 500), half.toDouble())
        assertEquals(1_201, history.size)
        assertEquals(start.plusSeconds(600), history.timeAt(0))
        assertEquals(2_400f, history.valueAt(history.size - 1))
    }

    @Test
    fun aSampleBeforeTheNewestRewindsTheHistoryToIt() {
        val history = History()
        for (second in 0L..10L) history.add(start.plusSeconds(second), second.toDouble())
        history.add(start.plusSeconds(5), 50.0)
        assertEquals(6, history.size)
        assertEquals(start.plusSeconds(4), history.timeAt(4))
        assertEquals(start.plusSeconds(5), history.timeAt(5))
        assertEquals(50f, history.valueAt(5))
    }

    @Test
    fun aHostClockSteppedBackStillMovesEveryInstrument() {
        val telemetry = Telemetry()
        val first = readings("v1/full.json")
        val at = first.generatedAt
        telemetry.heard(first.copy(cpuLoadPercent = 10.0))
        telemetry.heard(first.copy(generatedAt = at.plusSeconds(1), cpuLoadPercent = 20.0))
        telemetry.heard(first.copy(generatedAt = at.minusSeconds(30), cpuLoadPercent = 80.0))
        assertEquals(0.8f, telemetry.cpu.glide.target)
        assertEquals(at.minusSeconds(30), telemetry.heardAt)
        assertEquals("the history starts again where the clock went back to", 1, telemetry.cpu.history.size)
        assertEquals(3, telemetry.generation)
    }

    @Test(timeout = 10_000)
    fun aReadingTooBigForAFloatStillDrawsFinite() {
        assertTrue(niceCeiling(Float.POSITIVE_INFINITY).isFinite())
        assertTrue(niceCeiling(Float.MAX_VALUE).isFinite())
        val telemetry = Telemetry()
        val first = readings("v1/full.json")
        val huge = first.copy(
            cpuLoadPercent = 1e39,
            coreLoadPercent = listOf(1e39, 50.0),
            network = Network(1e39, 1e300),
            disks = first.disks.orEmpty().map { it.copy(readBytesPerSecond = 1e40, writeBytesPerSecond = Double.MAX_VALUE) },
        )
        telemetry.heard(huge)
        telemetry.step(0.25f)
        val glides = listOf(telemetry.cpu.glide, telemetry.receive.glide, telemetry.transmit.glide, telemetry.read.glide, telemetry.write.glide, telemetry.networkScale, telemetry.diskScale) +
            telemetry.cores
        for (glide in glides) assertTrue("${glide.target} ${glide.value}", glide.target.isFinite() && glide.value.isFinite())
    }

    @Test
    fun twoDisksAlikeInSizeAndRateBothCount() {
        // The Host lists each device once, so two alike entries are two disks.
        val telemetry = Telemetry()
        val disk = Disk("disk-a", 1_000, 500, 500, 1_000.0, 2_000.0)
        val disks = listOf(disk, disk.copy(mountPoint = "disk-b"))
        telemetry.heard(readings("v1/full.json").copy(disks = disks))
        assertEquals(2_000f, telemetry.read.glide.target)
        assertEquals(4_000f, telemetry.write.glide.target)
        assertEquals(2_000.0 to 4_000.0, diskTotals(disks))
    }

    @Test
    fun everyCoreKeepsItsOwnHistory() {
        val telemetry = Telemetry()
        val first = readings("v1/full.json")
        telemetry.heard(first)
        telemetry.heard(first.copy(generatedAt = first.generatedAt.plusSeconds(1), coreLoadPercent = listOf(10.0, 20.0, 30.0, 40.0)))
        assertEquals(listOf(2, 2, 2, 2), telemetry.coreHistories.map { it.size })
        assertEquals(listOf(0.625f, 0.12f, 1f, 0f), telemetry.coreHistories.map { it.valueAt(0) })
        assertEquals(listOf(0.1f, 0.2f, 0.3f, 0.4f), telemetry.coreHistories.map { it.valueAt(1) })
    }

    @Test
    fun aSnapshotLeavingReadingsOutKeepsTheirHistoriesWithAGap() {
        val telemetry = Telemetry()
        val first = readings("v1/full.json")
        telemetry.heard(first)
        val bar = telemetry.feedMeter(0, 0)
        telemetry.heard(first.copy(generatedAt = first.generatedAt.plusSeconds(1), coreLoadPercent = null, disks = null, feed = null))
        assertEquals("every core keeps its history, with a gap", listOf(2, 2, 2, 2), telemetry.coreHistories.map { it.size })
        assertTrue(telemetry.coreHistories.all { it.valueAt(1).isNaN() })
        assertEquals(listOf(0f, 0f, 0f, 0f), telemetry.cores.map { it.target })
        assertTrue("the disk totals keep their history, with a gap", listOf(telemetry.read, telemetry.write).all { it.history.size == 2 && it.history.valueAt(1).isNaN() })
        assertTrue("a feed bar is kept while the feed is away", bar === telemetry.feedMeter(0, 0))
        telemetry.heard(first.copy(generatedAt = first.generatedAt.plusSeconds(2)))
        assertEquals(listOf(3, 3, 3, 3), telemetry.coreHistories.map { it.size })
        assertEquals(0.625f, telemetry.cores[0].target)
    }

    @Test
    fun aFeedUsageBarGlidesToEachNewSnapshot() {
        val telemetry = Telemetry()
        val first = readings("v1/full.json")
        val feed = first.feed!!
        val s = feed.sections.indexOfFirst { section -> section.rows.any { it is Row.Meter } }
        val r = feed.sections[s].rows.indexOfFirst { it is Row.Meter }
        telemetry.heard(first)
        val bar = telemetry.feedMeter(s, r)!!
        assertEquals((feed.sections[s].rows[r] as Row.Meter).value.toFloat(), bar.target)
        telemetry.step(2f)
        val was = bar.value
        val rows = feed.sections[s].rows.toMutableList().also { it[r] = (it[r] as Row.Meter).copy(value = 0.8) }
        val sections = feed.sections.toMutableList().also { it[s] = it[s].copy(rows = rows) }
        telemetry.heard(first.copy(generatedAt = first.generatedAt.plusSeconds(1), feed = feed.copy(sections = sections)))
        assertEquals(0.8f, bar.target)
        assertEquals("the bar starts from where it was", was, bar.value)
        telemetry.step(0.1f)
        assertTrue("the bar eases toward the new value: ${bar.value}", bar.value > was && bar.value < 0.8f)
        assertEquals(null, telemetry.feedMeter(s, rows.size))
    }
}
