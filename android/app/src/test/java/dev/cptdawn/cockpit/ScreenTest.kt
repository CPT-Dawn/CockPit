package dev.cptdawn.cockpit

import java.io.File
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenTest {
    private val contract = File(System.getProperty("cockpit.contract") ?: "../../contract")

    private fun example(path: String) = File(contract, "examples/$path").readText()

    @Test
    fun aV1SnapshotShowsItsTimeCpuAndRam() {
        val screen = Screen.LinkLost.after(LinkEvent.Connected).after(LinkEvent.Line(example("v1/full.json")))

        assertEquals(
            Screen.Readings(
                time = Instant.parse("2026-12-06T18:00:01.250Z"),
                cpuLoadPercent = 37.5,
                ram = Ram(totalBytes = 33_347_502_080, usedBytes = 20_752_302_080, availableBytes = 12_595_200_000),
            ),
            screen,
        )
    }

    @Test
    fun everyV1ExampleInTheContractShowsReadings() {
        val examples = File(contract, "examples/v1").listFiles { f -> f.extension == "json" }!!.sorted()
        assertTrue("no v1 examples under $contract", examples.size >= 2)

        for (file in examples) {
            val screen = Screen.LinkLost.after(LinkEvent.Line(file.readText()))
            assertTrue("${file.name} led to $screen", screen is Screen.Readings)
        }
    }

    @Test
    fun unknownFieldsAreIgnored() {
        val screen = Screen.LinkLost.after(LinkEvent.Line(example("v1/unknown-fields.json")))

        assertEquals(
            Screen.Readings(
                time = Instant.parse("2026-12-06T18:00:03Z"),
                cpuLoadPercent = 100.0,
                ram = Ram(totalBytes = 4_294_967_296, usedBytes = 4_294_967_296, availableBytes = 0),
            ),
            screen,
        )
    }

    @Test
    fun readingsTheHostLeftOutAreNull() {
        val first = Screen.LinkLost.after(LinkEvent.Line(example("v1/first-sample.json")))
        val missing = Screen.LinkLost.after(LinkEvent.Line(example("v1/readings-missing.json")))

        assertEquals(null, (first as Screen.Readings).cpuLoadPercent)
        assertEquals(Ram(8_589_934_592, 2_147_483_648, 6_442_450_944), first.ram)
        assertEquals(Screen.Readings(Instant.parse("2026-12-06T18:00:02Z"), null, null), missing)
    }

    @Test
    fun everyFutureExampleInTheContractAsksForAnUpdate() {
        val examples = File(contract, "examples/future").listFiles { f -> f.extension == "json" }!!.sorted()
        assertTrue("no future examples under $contract", examples.isNotEmpty())

        for (file in examples) {
            val screen = Screen.LinkLost.after(LinkEvent.Line(file.readText()))
            assertTrue("${file.name} led to $screen", screen is Screen.UpdateApp)
        }
        assertEquals(Screen.UpdateApp("2"), Screen.LinkLost.after(LinkEvent.Line(example("future/unknown-version.json"))))
        assertEquals(Screen.UpdateApp("9223372036854775808"), Screen.LinkLost.after(LinkEvent.Line(example("future/huge-version.json"))))
        assertEquals(Screen.UpdateApp("1.5"), Screen.LinkLost.after(LinkEvent.Line(example("future/fractional-version.json"))))
    }

    @Test
    fun losingTheLinkGoesBlackAndTheNextSnapshotShowsReadingsAgain() {
        val shown = Screen.LinkLost.after(LinkEvent.Connected).after(LinkEvent.Line(example("v1/full.json")))

        val lost = shown.after(LinkEvent.Lost)
        val reconnected = lost.after(LinkEvent.Connected)
        val back = reconnected.after(LinkEvent.Line(example("v1/first-sample.json")))

        assertEquals(Screen.LinkLost, lost)
        assertEquals(Screen.LinkLost, reconnected)
        assertEquals(Instant.parse("2026-12-06T18:00:00Z"), (back as Screen.Readings).time)
    }

    @Test
    fun aLineThatIsNotASnapshotLeavesTheScreenAsItWas() {
        val shown = Screen.LinkLost.after(LinkEvent.Line(example("v1/full.json")))

        for (line in listOf("", "not json", "[1, 2]", "{}", """{"version": "1"}""", """{"version": 1, "generated_at": "yesterday", "system": {}}""", """{"version": 1, "generated_at": "2026-12-06T18:00:00Z"}""")) {
            assertEquals("after ${line.ifEmpty { "an empty line" }}", shown, shown.after(LinkEvent.Line(line)))
        }
    }

    @Test
    fun versionOneWrittenAsADecimalIsStillVersionOne() {
        val line = example("v1/full.json").replace("\"version\": 1,", "\"version\": 1.0,")

        assertTrue("led to ${Screen.LinkLost.after(LinkEvent.Line(line))}", Screen.LinkLost.after(LinkEvent.Line(line)) is Screen.Readings)
    }

    @Test
    fun aV1SnapshotAfterAnUpdateScreenShowsReadings() {
        val update = Screen.LinkLost.after(LinkEvent.Line(example("future/unknown-version.json")))

        val screen = update.after(LinkEvent.Line(example("v1/full.json")))

        assertTrue("led to $screen", screen is Screen.Readings)
    }
}
