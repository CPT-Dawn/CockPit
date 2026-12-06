package dev.cptdawn.cockpit

import java.util.Locale

private const val GIB = 1_073_741_824.0

/**
 * The system readings as the plain view writes them, one line each. A reading the Host left
 * out shows as `--`; the GPU line is left out on a PC without an NVIDIA GPU, and each disk the
 * Host listed gets a line.
 */
fun lines(readings: Screen.Readings): List<String> = buildList {
    add("CPU " + (percent(readings.cpuLoadPercent)) + (readings.cpuTemperatureCelsius?.let { " · " + celsius(it) } ?: ""))
    add("Cores " + (readings.coreLoadPercent?.joinToString(" ") { "%.0f".format(Locale.ROOT, it) } ?: "--"))
    add(readings.ram?.let { "RAM %s used · %s available".format(Locale.ROOT, gib(it.usedBytes), gib(it.availableBytes)) } ?: "RAM --")
    readings.gpu?.let { gpu ->
        val parts = listOfNotNull(
            percent(gpu.loadPercent),
            gpu.temperatureCelsius?.let(::celsius),
            if (gpu.vramUsedBytes != null && gpu.vramTotalBytes != null) {
                "VRAM %.1f of %s".format(Locale.ROOT, gpu.vramUsedBytes / GIB, gib(gpu.vramTotalBytes))
            } else {
                null
            },
        )
        add("GPU " + parts.joinToString(" · "))
    }
    readings.disks?.forEach { disk ->
        add(
            "Disk %s %.1f of %s · read %s · write %s".format(
                Locale.ROOT,
                disk.mountPoint,
                disk.usedBytes / GIB,
                gib(disk.totalBytes),
                rate(disk.readBytesPerSecond),
                rate(disk.writeBytesPerSecond),
            ),
        )
    }
    add(readings.network?.let { "Net down %s · up %s".format(Locale.ROOT, rate(it.receiveBytesPerSecond), rate(it.transmitBytesPerSecond)) } ?: "Net --")
    add("Up " + (readings.uptimeSeconds?.let(::uptime) ?: "--"))
}

private fun percent(value: Double?): String = value?.let { "%.0f %%".format(Locale.ROOT, it) } ?: "--"

private fun celsius(value: Double): String = "%.0f °C".format(Locale.ROOT, value)

private fun gib(bytes: Long): String = "%.1f GiB".format(Locale.ROOT, bytes / GIB)

/** Bytes a second in decimal units, as network and disk speeds are usually given. */
private fun rate(bytesPerSecond: Double?): String =
    when {
        bytesPerSecond == null -> "--"
        bytesPerSecond >= 1_000_000 -> "%.1f MB/s".format(Locale.ROOT, bytesPerSecond / 1_000_000)
        else -> "%.0f kB/s".format(Locale.ROOT, bytesPerSecond / 1_000)
    }

private fun uptime(seconds: Long): String {
    val days = seconds / 86_400
    val hours = seconds % 86_400 / 3_600
    val minutes = seconds % 3_600 / 60
    return if (days > 0) "$days d $hours h" else "$hours h $minutes min"
}
