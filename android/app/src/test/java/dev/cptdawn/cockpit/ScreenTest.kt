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
        val screen = Screen.LinkLost.after(LinkEvent.Connected).after(LinkEvent.Line(example("v1/full.json"))) as Screen.Readings

        assertEquals(Instant.parse("2026-12-06T18:00:01.250Z"), screen.time)
        assertEquals(37.5, screen.cpuLoadPercent)
        assertEquals(Ram(totalBytes = 33_347_502_080, usedBytes = 20_752_302_080, availableBytes = 12_595_200_000), screen.ram)
    }

    @Test
    fun aSnapshotCarriesTheFansAndTheAnswerToTheLastCommand() {
        fun read(path: String) = Screen.LinkLost.after(LinkEvent.Line(example(path))) as Screen.Readings

        val full = read("v1/full.json")
        assertEquals(Fans(mode = FanMode.AUTO, cpuRpm = 2650, gpuRpm = 2900), full.fans)
        assertEquals(Answer(id = "c41", ok = false, error = "cannot write fan_speed"), full.answer)
        assertEquals(FanMode.MAX, read("v1/standby.json").fans?.mode)
        // A PC without fan control, and a link that has sent no Command.
        assertEquals(null, read("v1/readings-missing.json").fans)
        assertEquals(null, read("v1/readings-missing.json").answer)
    }

    @Test
    fun aSnapshotCarriesTheDefaultOutput() {
        fun read(path: String) = Screen.LinkLost.after(LinkEvent.Line(example(path))) as Screen.Readings
        fun withSound(sound: String) = Screen.LinkLost.after(LinkEvent.Line(example("v1/readings-missing.json").trimEnd().removeSuffix("}") + ""","sound":$sound}""")) as Screen.Readings

        assertEquals(Sound(output = Output(name = "Headphones", volume = 0.4, muted = false), mic = Mic(muted = false, recording = true), camera = Camera(on = true, inUse = false)), read("v1/full.json").sound)
        assertEquals(true, read("v1/standby.json").sound?.output?.muted)
        // A PC without a default output, or a Host before it.
        assertEquals(null, read("v1/readings-missing.json").sound)
        assertEquals(Sound(output = null), withSound("""{}""").sound)
        // An output without its name, volume or mute is none; a volume past 1 shows as 1.
        assertEquals(Sound(output = null), withSound("""{"output":{"volume":0.5,"muted":false}}""").sound)
        assertEquals(Sound(output = null), withSound("""{"output":{"name":"Speakers","volume":"0.5","muted":false}}""").sound)
        assertEquals(Output("Speakers", 1.0, true), withSound("""{"output":{"name":"Speakers","volume":1.5,"muted":true}}""").sound?.output)
        // The mic without an output, and a mic without its mute or its recording, which is none.
        assertEquals(Sound(output = null, mic = Mic(muted = true, recording = false)), withSound("""{"mic":{"muted":true,"recording":false}}""").sound)
        assertEquals(Sound(output = null), withSound("""{"mic":{"muted":true}}""").sound)
        assertEquals(Sound(output = null), withSound("""{"mic":{"muted":"yes","recording":false}}""").sound)
        // The camera, with both its members, or none.
        assertEquals(Camera(on = true, inUse = true), withSound("""{"camera":{"on":true,"in_use":true}}""").sound?.camera)
        assertEquals(null, withSound("""{"camera":{"on":false}}""").sound?.camera)
        assertEquals(null, withSound("""{"camera":{"on":"false","in_use":false}}""").sound?.camera)
    }

    @Test
    fun aFullV1SnapshotShowsEverySystemReading() {
        val screen = Screen.LinkLost.after(LinkEvent.Line(example("v1/full.json"))) as Screen.Readings

        assertEquals(listOf(62.5, 12.0, 100.0, 0.0), screen.coreLoadPercent)
        assertEquals(71.5, screen.cpuTemperatureCelsius)
        assertEquals(Gpu(loadPercent = 23.0, vramUsedBytes = 2_147_483_648, vramTotalBytes = 8_585_740_288, temperatureCelsius = 52.0), screen.gpu)
        assertEquals(
            listOf(
                Disk("/", 1_006_632_960_000, 332_188_876_800, 623_242_854_400, readBytesPerSecond = 1_024_000.0, writeBytesPerSecond = 2_048_000.0),
                Disk("/boot", 1_071_624_192, 150_994_944, 920_629_248, readBytesPerSecond = 0.0, writeBytesPerSecond = 0.0),
            ),
            screen.disks,
        )
        assertEquals(Network(receiveBytesPerSecond = 2_000_000.0, transmitBytesPerSecond = 300_000.0), screen.network)
        assertEquals(31_582L, screen.uptimeSeconds)
        assertEquals(0.42, screen.pcBacklight)
    }

    @Test
    fun theFirstSampleHasNoRatesYet() {
        val screen = Screen.LinkLost.after(LinkEvent.Line(example("v1/first-sample.json"))) as Screen.Readings

        assertEquals(null, screen.coreLoadPercent)
        assertEquals(48.0, screen.cpuTemperatureCelsius)
        assertEquals(listOf(Disk("/", 1_006_632_960_000, 332_188_876_800, 623_242_854_400, null, null)), screen.disks)
        assertEquals(Network(null, null), screen.network)
        assertEquals(null, screen.gpu)
        assertEquals(12L, screen.uptimeSeconds)
    }

    @Test
    fun aDiskWithoutItsSizesIsLeftOutAndTheRestStay() {
        val line = """{"version": 1, "generated_at": "2026-12-06T18:00:00Z", "system": {"disks": [
            {"mount_point": "/", "total_bytes": 100, "used_bytes": 40, "available_bytes": 60},
            {"mount_point": "/broken", "used_bytes": 1},
            "not a disk"
        ], "cpu": {"core_load_percent": [10, "x", 30]}}}"""

        val screen = Screen.LinkLost.after(LinkEvent.Line(line)) as Screen.Readings

        assertEquals(listOf(Disk("/", 100, 40, 60, null, null)), screen.disks)
        assertEquals(null, screen.coreLoadPercent)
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
                gpu = Gpu(loadPercent = 12.0, vramUsedBytes = null, vramTotalBytes = null, temperatureCelsius = null),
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
    fun readsTheThresholdsTheHostJudgesBy() {
        val line = """{"version": 1, "generated_at": "2026-12-06T18:00:00Z", "system": {}, "thresholds": {"cpu_warn_celsius": 85.0, "cpu_critical_celsius": 100, "gpu_warn_celsius": 70.5, "gpu_critical_celsius": 88.0, "ram_available_below_gb": 4.0, "disk_full_above_percent": 80.0}}"""

        val screen = Screen.LinkLost.after(LinkEvent.Line(line)) as Screen.Readings

        assertEquals(Thresholds(85.0, 100.0, 70.5, 88.0, 4.0), screen.thresholds)
        // The contract's full example carries the Host's defaults.
        assertEquals(Thresholds(), (Screen.LinkLost.after(LinkEvent.Line(example("v1/full.json"))) as Screen.Readings).thresholds)
    }

    @Test
    fun withoutThresholdsTheHostsDefaultsHold() {
        val line = """{"version": 1, "generated_at": "2026-12-06T18:00:00Z", "system": {}, "thresholds": {"cpu_warn_celsius": "hot", "gpu_critical_celsius": 99}}"""

        val screen = Screen.LinkLost.after(LinkEvent.Line(line)) as Screen.Readings

        assertEquals(Thresholds(gpuCriticalCelsius = 99.0), screen.thresholds)
        assertEquals(Thresholds(90.0, 95.0, 80.0, 90.0, 2.0), Thresholds())
    }

    @Test
    fun aVersionThatOnlyRoundsToOneAsksForAnUpdate() {
        for (version in listOf("1.0000000000000001", "0.99999999999999999", "1.00000000000000000000001e0")) {
            val line = example("v1/full.json").replace("\"version\": 1,", "\"version\": $version,")

            assertEquals(Screen.UpdateApp(version), Screen.LinkLost.after(LinkEvent.Line(line)))
        }
        for (version in listOf("1e0", "10e-1", "1.000")) {
            val line = example("v1/full.json").replace("\"version\": 1,", "\"version\": $version,")

            assertTrue("$version led to ${Screen.LinkLost.after(LinkEvent.Line(line))}", Screen.LinkLost.after(LinkEvent.Line(line)) is Screen.Readings)
        }
    }

    @Test
    fun aV1SnapshotAfterAnUpdateScreenShowsReadings() {
        val update = Screen.LinkLost.after(LinkEvent.Line(example("future/unknown-version.json")))

        val screen = update.after(LinkEvent.Line(example("v1/full.json")))

        assertTrue("led to $screen", screen is Screen.Readings)
    }

    @Test
    fun theHostsAlertsShowCriticalFirstInTheirTone() {
        val line = example("v1/full.json").replace(
            "\"alerts\": [",
            """"alerts": [{"source": "cpu", "tone": "warn", "text": "CPU 91 °C"}, {"source": "x", "tone": "from-a-later-host", "text": "Odd"}, {"source": "y", "tone": "critical"},""",
        )
        val screen = Screen.LinkLost.after(LinkEvent.Line(line)) as Screen.Readings

        assertEquals(
            listOf(
                Alert(Tone.CRITICAL, "Systems docker down", "feed:systems:docker"),
                Alert(Tone.CRITICAL, "CI OWNER/REPO red", "feed:ci:OWNER/REPO"),
                // A tone the app does not know still calls out, as a warning; an alert with no text is skipped.
                Alert(Tone.WARN, "CPU 91 °C", "cpu"),
                Alert(Tone.WARN, "Odd", "x"),
            ),
            screen.called,
        )
    }

    @Test
    fun aSnapshotWithoutAlertsIsAllClear() {
        val screen = Screen.LinkLost.after(LinkEvent.Line(example("v1/readings-missing.json"))) as Screen.Readings
        assertEquals(emptyList<Alert>(), screen.called)
    }

    @Test
    fun theTabletsOwnAlertsJoinTheHostsAndOutliveEachSnapshot() {
        val hot = listOf(Alert(Tone.WARN, "Tablet battery 47 °C", "tablet:battery-heat"))
        val first = (Screen.LinkLost.after(LinkEvent.Line(example("v1/full.json"))) as Screen.Readings).withTablet(hot)
        val next = first.after(LinkEvent.Line(example("v1/full.json"))) as Screen.Readings

        assertEquals(listOf("Systems docker down", "CI OWNER/REPO red", "Tablet battery 47 °C"), next.called.map { it.text })
        assertEquals(listOf("Systems docker down", "CI OWNER/REPO red"), (next.withTablet(emptyList()) as Screen.Readings).called.map { it.text })
        assertEquals(Screen.LinkLost, Screen.LinkLost.withTablet(hot))
    }

    @Test
    fun theTabletsBatteryOutlivesEachSnapshot() {
        val warm = TabletBattery(Tone.WARN, charging = true)
        val first = (Screen.LinkLost.after(LinkEvent.Line(example("v1/full.json"))) as Screen.Readings).withTablet(emptyList(), warm)
        val next = first.after(LinkEvent.Line(example("v1/full.json"))) as Screen.Readings
        assertEquals(warm, next.tabletBattery)
        // A new link's first Snapshot has none until the tablet's own reading joins it again.
        assertEquals(null, (Screen.LinkLost.after(LinkEvent.Line(example("v1/full.json"))) as Screen.Readings).tabletBattery)
    }

    @Test
    fun criticalAlertsComeFirstAndEachToneKeepsItsOrder() {
        val alerts = listOf(Alert(Tone.WARN, "a"), Alert(Tone.CRITICAL, "b"), Alert(Tone.WARN, "c"), Alert(Tone.CRITICAL, "d"))
        assertEquals(listOf("b", "d", "a", "c"), alerts.criticalFirst().map { it.text })
    }
}
