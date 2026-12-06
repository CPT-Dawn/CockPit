package dev.cptdawn.cockpit

import java.io.File
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LinesTest {
    private val contract = File(System.getProperty("cockpit.contract") ?: "../../contract")

    private fun readings(path: String) =
        Screen.LinkLost.after(LinkEvent.Line(File(contract, "examples/$path").readText())) as Screen.Readings

    @Test
    fun aFullSnapshotShowsEveryReadingAsALine() {
        assertEquals(
            listOf(
                "CPU 38 % · 72 °C",
                "Cores 63 12 100 0",
                "RAM 19.3 of 31.1 GiB used · 11.7 GiB available",
                "GPU 23 % · 52 °C · VRAM 2.0 of 8.0 GiB",
                "Disk / 309.4 of 937.5 GiB used · 580.4 GiB free · read 1.0 MB/s · write 2.0 MB/s",
                "Disk /boot 0.1 of 1.0 GiB used · 0.9 GiB free · read 0 kB/s · write 0 kB/s",
                "Net down 2.0 MB/s · up 300 kB/s",
                "Up 8 h 46 min",
            ),
            lines(readings("v1/full.json")),
        )
    }

    @Test
    fun readingsTheHostLeftOutShowAsDashesAndNoGpuShowsNoGpuLine() {
        assertEquals(
            listOf(
                "CPU --",
                "Cores --",
                "RAM --",
                "Net --",
                "Up --",
            ),
            lines(Screen.Readings(Instant.EPOCH, null, null)),
        )
    }

    @Test
    fun ratesTheHostCannotGiveYetShowAsDashes() {
        val shown = lines(readings("v1/first-sample.json"))

        assertTrue(shown.toString(), "Disk / 309.4 of 937.5 GiB used · 580.4 GiB free · read -- · write --" in shown)
        assertTrue(shown.toString(), "Net down -- · up --" in shown)
        assertTrue(shown.toString(), "CPU -- · 48 °C" in shown)
    }

    @Test
    fun aGpuThatReportsOnlySomeReadingsShowsTheOnesItReports() {
        fun gpuLine(gpu: Gpu) = lines(Screen.Readings(Instant.EPOCH, null, null, gpu = gpu)).single { it.startsWith("GPU") }

        assertEquals("GPU -- · VRAM 2.0 GiB used", gpuLine(Gpu(null, 2_147_483_648, null, null)))
        assertEquals("GPU 5 % · VRAM 8.0 GiB total", gpuLine(Gpu(5.0, null, 8_589_934_592, null)))
        assertEquals("GPU -- · 40 °C", gpuLine(Gpu(null, null, null, 40.0)))
    }

    @Test
    fun theLinesAlwaysFitTheScreensHeight() {
        for (count in 1..40) {
            for (height in listOf(120f, 300f, 480f, 600f, 800f)) {
                val size = lineSizeDp(height, count)
                // The clock is two lines tall, every line is 1.25 times its size, and gaps of 0.3
                // times it separate the rows.
                val used = (count + 2) * 1.25f * size + 0.3f * size * count
                assertTrue("$count lines at $size dp take $used of $height dp", used <= height)
            }
        }
        assertEquals(28f, lineSizeDp(600f, 9))
    }

    @Test
    fun uptimeOverADayCountsDays() {
        assertEquals("Up 2 d 3 h", lines(Screen.Readings(Instant.EPOCH, null, null, uptimeSeconds = 2 * 86_400L + 3 * 3_600 + 59)).last())
    }
}
