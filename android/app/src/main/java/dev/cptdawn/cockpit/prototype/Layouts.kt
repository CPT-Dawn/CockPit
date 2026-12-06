package dev.cptdawn.cockpit.prototype

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

private val hm = DateTimeFormatter.ofPattern("HH:mm", Locale.UK)
private val sec = DateTimeFormatter.ofPattern("ss", Locale.UK)
private val day = DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", Locale.UK)

private fun Instant.local() = atZone(ZoneId.systemDefault())

private val gap = 12.dp
private val edge = 16.dp

// Blocks the layouts share.

@Composable
private fun Clock(now: Instant, size: TextUnit, modifier: Modifier = Modifier, mono: Boolean = false, center: Boolean = false) {
    Column(modifier, horizontalAlignment = if (center) Alignment.CenterHorizontally else Alignment.Start) {
        Row(verticalAlignment = Alignment.Bottom) {
            Txt(hm.format(now.local()), size, Nebula.text, FontWeight.Light, mono = mono)
            Txt(":" + sec.format(now.local()), size * 0.38f, Nebula.mint, FontWeight.Light, mono = mono, modifier = Modifier.padding(bottom = (size.value * 0.16f).dp))
        }
        Txt(day.format(now.local()), size * 0.2f, Nebula.dim, spacing = size * 0.004f)
    }
}

@Composable
private fun Memory(s: Sample, mono: Boolean = false) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Reading("RAM", "${gib(s.ram.usedBytes)} used · ${gib(s.ram.availableBytes)} free", mono)
        Bar(s.ram.usedBytes.toDouble() / s.ram.totalBytes, if (s.ram.availableBytes < 2 * GIB) Tone.CRITICAL else Tone.OK, Modifier.fillMaxWidth())
        Reading("VRAM", "${gib(s.vramUsedBytes)} of ${gib(s.vramTotalBytes)}", mono)
        Bar(s.vramUsedBytes.toDouble() / s.vramTotalBytes, Tone.BUSY, Modifier.fillMaxWidth())
    }
}

@Composable
private fun Reading(label: String, value: String, mono: Boolean = false, tone: Tone = Tone.MUTED) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Caption(label, modifier = Modifier.width(56.dp))
        Txt(value, 13.sp, if (tone == Tone.MUTED) Nebula.text else tone.color(), mono = mono, align = TextAlign.End, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun Network(s: Sample, graph: Int, mono: Boolean = false) {
    Column {
        Row(Modifier.fillMaxWidth()) {
            Caption("NET", modifier = Modifier.width(56.dp))
            Txt("▲ " + rate(s.uploadBytesPerSecond), 13.sp, Nebula.violet, mono = mono, modifier = Modifier.weight(1f), align = TextAlign.End)
            Txt("▼ " + rate(s.downloadBytesPerSecond), 13.sp, Nebula.cyan, mono = mono, modifier = Modifier.weight(1f), align = TextAlign.End)
        }
        Box(Modifier.fillMaxWidth().height(graph.dp).padding(top = 4.dp)) {
            Sparkline(s.downloadHistory, Nebula.cyan, Modifier.fillMaxSize())
            Sparkline(s.uploadHistory, Nebula.violet, Modifier.fillMaxSize(), ceiling = s.downloadHistory.max() * 1.15)
        }
    }
}

@Composable
private fun Disks(s: Sample, mono: Boolean = false) {
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        s.disks.forEach { d ->
            val tone = if (d.usedFraction > 0.9) Tone.WARN else Tone.OK
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Txt(d.mount, 12.sp, Nebula.dim, mono = mono, modifier = Modifier.weight(1f))
                Txt(percent(d.usedFraction * 100), 12.sp, tone.color(), FontWeight.SemiBold, mono = mono, modifier = Modifier.width(40.dp), align = TextAlign.End)
                Txt("R " + rate(d.readBytesPerSecond), 11.sp, Nebula.muted, mono = true, modifier = Modifier.width(92.dp), align = TextAlign.End)
                Txt("W " + rate(d.writeBytesPerSecond), 11.sp, Nebula.muted, mono = true, modifier = Modifier.width(92.dp), align = TextAlign.End)
            }
            Bar(d.usedFraction, tone, Modifier.fillMaxWidth(), 3.dp)
        }
    }
}

@Composable
private fun CpuGpuGraph(s: Sample, height: Int) {
    Column {
        Row {
            Caption("CPU", Nebula.mint, Modifier.padding(end = 10.dp))
            Caption("GPU", Nebula.violet, Modifier.weight(1f))
            Caption("last 10 min", Nebula.muted)
        }
        Box(Modifier.fillMaxWidth().height(height.dp).padding(top = 4.dp)) {
            Sparkline(s.cpuHistory, Nebula.mint, Modifier.fillMaxSize(), ceiling = 100.0)
            Sparkline(s.gpuHistory, Nebula.violet, Modifier.fillMaxSize(), ceiling = 100.0)
        }
    }
}

@Composable
private fun Glances(feed: BarFeed, columns: Int, big: Boolean = false, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        feed.glance.chunked(columns).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { row.forEach { GlanceChip(it, big = big) } }
        }
        if (feed.stale) Caption("bar feed stale", Nebula.warn)
    }
}

@Composable
private fun Alerts(alerts: List<Alert>, big: Boolean = false, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) { alerts.forEach { AlertPill(it, big = big) } }
}

@Composable
private fun FeedColumn(feed: BarFeed, ids: List<String>, now: Instant, modifier: Modifier = Modifier, mono: Boolean = false) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        feed.sections.filter { it.id in ids }.forEach { FeedSection(it, now, mono = mono) }
    }
}

private val quotas = listOf("claude", "codex", "agy")
private val work = listOf("factory")
private val lab = listOf("lab", "ci")

private fun cpuTone(s: Sample) = toneFor(s.cpuTempC, 90.0, 95.0)

private fun gpuTone(s: Sample) = toneFor(s.gpuTempC, 80.0, 90.0)

// A · Bridge: system on the left, time and attention in the middle, the factory on the right.

@Composable
fun Bridge(s: Sample, view: View) {
    Row(Modifier.fillMaxSize().padding(edge), horizontalArrangement = Arrangement.spacedBy(gap)) {
        if (view == View.FULL) {
            Panel(Modifier.width(352.dp).fillMaxHeight(), "System") {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    ArcGauge(s.cpuLoadPercent / 100, percent(s.cpuLoadPercent), "CPU", cpuTone(s), 148.dp, sub = celsius(s.cpuTempC))
                    ArcGauge(s.gpuLoadPercent / 100, percent(s.gpuLoadPercent), "GPU", gpuTone(s), 148.dp, sub = celsius(s.gpuTempC))
                }
                Caption("${s.coreLoadPercent.size} cores")
                CoreBars(s.coreLoadPercent, Modifier.fillMaxWidth().height(56.dp).padding(top = 4.dp))
                Spacer(Modifier.height(12.dp))
                CpuGpuGraph(s, 84)
                Spacer(Modifier.height(12.dp))
                Memory(s)
                Spacer(Modifier.height(12.dp))
                Network(s, 64)
                Spacer(Modifier.height(10.dp))
                Disks(s)
                Spacer(Modifier.weight(1f))
                Reading("UPTIME", uptime(s.uptime))
            }
        } else {
            Spacer(Modifier.width(352.dp))
        }
        Column(Modifier.width(if (view == View.FULL) 380.dp else 520.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(gap)) {
            if (view == View.STANDBY) Spacer(Modifier.weight(1f))
            Panel(Modifier.fillMaxWidth()) {
                Clock(s.time, if (view == View.FULL) 92.sp else 120.sp, Modifier.fillMaxWidth(), center = true)
            }
            if (view == View.FULL && s.track != null) Panel(Modifier.fillMaxWidth(), "Playing") { TrackLine(s.track, wide = false) }
            Panel(Modifier.fillMaxWidth(), "Glances") { Glances(s.feed, 2, big = view == View.STANDBY) }
            Panel(Modifier.fillMaxWidth().then(if (view == View.FULL) Modifier.weight(1f) else Modifier), "Alerts", accent = Nebula.warn) {
                Alerts(s.alerts, big = view == View.STANDBY)
            }
            if (view == View.STANDBY) Spacer(Modifier.weight(0.6f))
        }
        if (view == View.FULL) {
            Panel(Modifier.fillMaxSize(), "Factory") {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    FeedColumn(s.feed, quotas + work, s.time, Modifier.weight(1f))
                    FeedColumn(s.feed, lab, s.time, Modifier.weight(1f))
                }
            }
        }
    }
}

// B · Horizon: three bands, time on top, instruments in the middle, the factory along the bottom.

@Composable
fun Horizon(s: Sample, view: View) {
    Column(Modifier.fillMaxSize().padding(edge), verticalArrangement = Arrangement.spacedBy(gap)) {
        if (view == View.STANDBY) Spacer(Modifier.weight(1f))
        Row(Modifier.fillMaxWidth().height(if (view == View.FULL) 136.dp else 300.dp), horizontalArrangement = Arrangement.spacedBy(gap)) {
            Panel(Modifier.width(if (view == View.FULL) 330.dp else 620.dp).fillMaxHeight()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterStart) { Clock(s.time, if (view == View.FULL) 76.sp else 150.sp) }
            }
            if (view == View.FULL && s.track != null) {
                Panel(Modifier.width(410.dp).fillMaxHeight(), "Playing") { TrackLine(s.track) }
            }
            Panel(Modifier.weight(1f).fillMaxHeight(), "Glances") { Glances(s.feed, if (view == View.FULL) 3 else 2, big = view == View.STANDBY) }
        }
        Panel(Modifier.fillMaxWidth(), accent = Nebula.warn) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Caption("Alerts", Nebula.warn)
                s.alerts.forEach { AlertPill(it, big = view == View.STANDBY) }
                if (view == View.FULL) {
                    Spacer(Modifier.weight(1f))
                    Caption("Uptime")
                    Txt(uptime(s.uptime), 13.sp)
                }
            }
        }
        if (view == View.FULL) {
            Row(Modifier.fillMaxWidth().height(238.dp), horizontalArrangement = Arrangement.spacedBy(gap)) {
                Panel(Modifier.width(392.dp).fillMaxHeight(), "CPU") {
                    Row {
                        ArcGauge(s.cpuLoadPercent / 100, percent(s.cpuLoadPercent), "load", cpuTone(s), 150.dp, sub = celsius(s.cpuTempC))
                        Column(Modifier.padding(start = 12.dp)) {
                            Caption("${s.coreLoadPercent.size} cores")
                            CoreBars(s.coreLoadPercent, Modifier.fillMaxWidth().height(60.dp).padding(top = 4.dp))
                        }
                    }
                    CpuGpuGraph(s, 34)
                }
                Panel(Modifier.width(246.dp).fillMaxHeight(), "GPU", accent = Nebula.violet) {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        ArcGauge(s.gpuLoadPercent / 100, percent(s.gpuLoadPercent), "load", gpuTone(s), 150.dp, sub = celsius(s.gpuTempC))
                    }
                    Reading("VRAM", gib(s.vramUsedBytes))
                    Bar(s.vramUsedBytes.toDouble() / s.vramTotalBytes, Tone.BUSY, Modifier.fillMaxWidth())
                }
                Panel(Modifier.width(286.dp).fillMaxHeight(), "Memory · Network") {
                    Reading("RAM", gib(s.ram.usedBytes) + " used")
                    Bar(s.ram.usedBytes.toDouble() / s.ram.totalBytes, Tone.OK, Modifier.fillMaxWidth())
                    Reading("FREE", gib(s.ram.availableBytes))
                    Sparkline(s.ramHistory, Nebula.mint, Modifier.fillMaxWidth().height(30.dp), ceiling = 100.0)
                    Spacer(Modifier.height(8.dp))
                    Network(s, 44)
                }
                Panel(Modifier.weight(1f).fillMaxHeight(), "Disks") { Disks(s) }
            }
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                Panel(Modifier.weight(1f).fillMaxHeight()) { FeedColumn(s.feed, quotas, s.time) }
                Panel(Modifier.weight(1f).fillMaxHeight()) { FeedColumn(s.feed, work, s.time) }
                Panel(Modifier.weight(1f).fillMaxHeight()) { FeedColumn(s.feed, listOf("lab"), s.time) }
                Panel(Modifier.weight(1f).fillMaxHeight()) { FeedColumn(s.feed, listOf("ci"), s.time) }
            }
        } else {
            Spacer(Modifier.weight(1f))
        }
    }
}

// C · Console: one large core reactor on the left, a terminal-like readout of everything else on the right.

@Composable
private fun Reactor(s: Sample, view: View, modifier: Modifier) {
    val cores = s.coreLoadPercent.map { glide((it / 100).toFloat()) }
    val load = glide((s.cpuLoadPercent / 100).toFloat())
    val heat = glide((s.cpuTempC / 100).toFloat())
    val heatTone = cpuTone(s)
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val c = Offset(size.width / 2, size.height / 2)
            val outer = size.minDimension / 2 - 12.dp.toPx()
            val ring = outer - 24.dp.toPx()
            val hairline = Stroke(1f)
            drawCircle(Nebula.muted.copy(alpha = 0.35f), outer, c, style = hairline)
            drawCircle(Nebula.muted.copy(alpha = 0.25f), ring * 0.55f, c, style = hairline)
            if (view == View.FULL) {
                // CPU temperature on the outer ring, 0-100 °C, its tone at the spec's thresholds.
                val box = Size(outer * 2, outer * 2)
                val tl = Offset(c.x - outer, c.y - outer)
                drawArc(heatTone.color().copy(alpha = 0.15f), -90f, 360f * heat, false, tl, box, style = Stroke(10.dp.toPx(), cap = StrokeCap.Round))
                drawArc(heatTone.color(), -90f, 360f * heat, false, tl, box, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round))
                // One spoke per core, its length the core's load.
                val sweep = 360f / cores.size
                cores.forEachIndexed { i, f ->
                    val a = Math.toRadians((-90 + sweep * i + sweep / 2).toDouble())
                    val r0 = ring * 0.6f
                    val r1 = r0 + (ring - r0) * f
                    val dir = Offset(cos(a).toFloat(), sin(a).toFloat())
                    drawLine(Nebula.muted.copy(alpha = 0.25f), c + dir * r0, c + dir * ring, 6.dp.toPx(), StrokeCap.Round)
                    val color = toneFor(f * 100.0, 85.0, 97.0).let { if (it == Tone.OK) Nebula.mint else it.color() }
                    drawLine(color.copy(alpha = 0.2f), c + dir * r0, c + dir * r1, 14.dp.toPx(), StrokeCap.Round)
                    drawLine(color, c + dir * r0, c + dir * r1, 6.dp.toPx(), StrokeCap.Round)
                }
                val inner = Size(ring * 1.1f, ring * 1.1f)
                drawArc(Nebula.cyan, -90f, 360f * load, false, Offset(c.x - ring * 0.55f, c.y - ring * 0.55f), inner, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
            }
        }
        if (view == View.FULL) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Txt(percent(s.cpuLoadPercent), 44.sp, Nebula.text, FontWeight.Light, mono = true)
                Caption("CPU · ${s.coreLoadPercent.size} cores")
                Txt(celsius(s.cpuTempC), 16.sp, heatTone.color(), FontWeight.SemiBold, mono = true)
            }
        } else {
            Clock(s.time, 96.sp, mono = true, center = true)
        }
    }
}

@Composable
fun Console(s: Sample, view: View) {
    Row(Modifier.fillMaxSize().padding(edge), horizontalArrangement = Arrangement.spacedBy(gap)) {
        Panel(Modifier.width(608.dp).fillMaxHeight(), if (view == View.FULL) "System" else null) {
            Row(Modifier.fillMaxWidth().height(if (view == View.FULL) 380.dp else 740.dp)) {
                Reactor(s, view, Modifier.weight(1f).fillMaxHeight())
                if (view == View.FULL) {
                    Column(Modifier.width(176.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ArcGauge(s.gpuLoadPercent / 100, percent(s.gpuLoadPercent), "GPU", gpuTone(s), 140.dp, sub = celsius(s.gpuTempC))
                        Reading("VRAM", gib(s.vramUsedBytes), mono = true)
                        Bar(s.vramUsedBytes.toDouble() / s.vramTotalBytes, Tone.BUSY, Modifier.fillMaxWidth())
                        Spacer(Modifier.height(8.dp))
                        Caption("Uptime")
                        Txt(uptime(s.uptime), 15.sp, mono = true)
                    }
                }
            }
            if (view == View.FULL) {
                Hairline(Modifier.fillMaxWidth().padding(vertical = 6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    Column(Modifier.weight(1f)) {
                        Memory(s, mono = true)
                        Spacer(Modifier.height(10.dp))
                        CpuGpuGraph(s, 60)
                    }
                    Column(Modifier.weight(1f)) {
                        Network(s, 52, mono = true)
                        Spacer(Modifier.height(10.dp))
                        Disks(s, mono = true)
                    }
                }
                Spacer(Modifier.weight(1f))
                Caption("Alerts", Nebula.warn)
                Spacer(Modifier.height(6.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    s.alerts.chunked(2).forEach { pair -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { pair.forEach { AlertPill(it) } } }
                }
            }
        }
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(gap)) {
            if (view == View.FULL) {
                Panel(Modifier.fillMaxWidth().height(112.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Clock(s.time, 56.sp, mono = true)
                        Spacer(Modifier.width(18.dp))
                        if (s.track != null) TrackLine(s.track, Modifier.weight(1f), wide = false)
                    }
                }
            }
            Panel(Modifier.fillMaxWidth(), "Glances") { Glances(s.feed, if (view == View.FULL) 3 else 2, big = view == View.STANDBY) }
            if (view == View.FULL) {
                Panel(Modifier.fillMaxWidth().weight(1f), "bar feed") {
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        FeedColumn(s.feed, quotas + work, s.time, Modifier.weight(1f), mono = true)
                        FeedColumn(s.feed, lab, s.time, Modifier.weight(1f), mono = true)
                    }
                }
            } else {
                Panel(Modifier.fillMaxWidth(), "Alerts", accent = Nebula.warn) { Alerts(s.alerts, big = true) }
            }
        }
    }
}
