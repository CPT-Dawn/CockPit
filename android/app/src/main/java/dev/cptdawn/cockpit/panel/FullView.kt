package dev.cptdawn.cockpit.panel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.State
import dev.cptdawn.cockpit.Alert
import dev.cptdawn.cockpit.Disk
import dev.cptdawn.cockpit.Gpu
import dev.cptdawn.cockpit.Network
import dev.cptdawn.cockpit.Ram
import dev.cptdawn.cockpit.BarFeed
import dev.cptdawn.cockpit.Glide
import dev.cptdawn.cockpit.Readout
import dev.cptdawn.cockpit.Row as FeedRow
import dev.cptdawn.cockpit.Screen
import dev.cptdawn.cockpit.Section
import dev.cptdawn.cockpit.Telemetry
import dev.cptdawn.cockpit.Thresholds
import dev.cptdawn.cockpit.Tone
import dev.cptdawn.cockpit.Track
import dev.cptdawn.cockpit.celsius
import dev.cptdawn.cockpit.clockText
import dev.cptdawn.cockpit.countText
import dev.cptdawn.cockpit.countdown
import dev.cptdawn.cockpit.criticalFirst
import dev.cptdawn.cockpit.dateText
import dev.cptdawn.cockpit.diskTotals
import dev.cptdawn.cockpit.gib
import dev.cptdawn.cockpit.rate
import dev.cptdawn.cockpit.uptime
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Where each panel sits in the 1280x800 design space: Horizon's three bands. */
object Grid {
    val clock = Area(14f, 14f, 330f, 112f)
    val playing = Area(354f, 14f, 470f, 112f)
    val alerts = Area(834f, 14f, 432f, 112f)
    val cpu = Area(14f, 136f, 346f, 318f)
    val gpu = Area(370f, 136f, 262f, 318f)
    val memory = Area(642f, 136f, 262f, 318f)
    val network = Area(914f, 136f, 352f, 154f)
    val disks = Area(914f, 300f, 352f, 154f)
    val feed = listOf(Area(14f, 464f, 286f, 322f), Area(310f, 464f, 330f, 322f), Area(650f, 464f, 330f, 322f), Area(990f, 464f, 276f, 322f))
    val all = listOf(clock, playing, alerts, cpu, gpu, memory, network, disks) + feed

    /** The hero panels, which wear corner brackets. */
    val hero = listOf(cpu, gpu)
}

private const val GIB = 1_073_741_824.0

/**
 * The full view: the clock, the track and the alerts on top; the reactor, the GPU and memory as
 * twin gauges, and network over disks in the middle; the factory's bar feed in four columns along the bottom.
 *
 * No glance chips here, by the owner's decision on #1 (made on #6): the glances show on Standby
 * only, and their critical ones reach this view as alerts. Its rich motion (data-driven plus calm
 * ambient) is the owner's decision on #1 too (made on #7), in place of "no distracting loops";
 * it stays burn-in safe and never strobes.
 */
@Composable
fun FullView(readings: Screen.Readings, telemetry: Telemetry, zone: ZoneId = ZoneId.systemDefault()) {
    val motion = rememberMotion(telemetry)
    CompositionLocalProvider(LocalMotion provides motion) {
        DesignFrame(Grid.all, accented = Grid.hero, hostSeconds = readings.time.epochSecond) {
            // Each panel takes only its slice, so a Snapshot recomposes only what changed; the feed's
            // clock is read only by its countdowns, so the feed itself recomposes only when it changes.
            val now = rememberUpdatedState(readings.time)
            val feed = remember(readings.feed) { readings.feed }
            // Panels with more than their room hold show it a page at a time, on the Host's clock.
            val turn = pageTurn(readings.time.epochSecond)
            ClockPanel(clockText(readings, zone), dateText(readings, zone), readings.uptimeSeconds)
            PlayingPanel(readings.track, telemetry)
            AlertsPanel(readings.called, turn)
            val limits = readings.thresholds
            CpuPanel(readings.cpuLoadPercent, readings.coreLoadPercent?.size ?: 0, readings.cpuTemperatureCelsius, limits, telemetry)
            GpuPanel(readings.gpu, limits, telemetry)
            MemoryPanel(readings.ram, limits, telemetry)
            NetworkPanel(readings.network, telemetry)
            DisksPanel(readings.disks, telemetry)
            FeedPanels(feed, now, readings.utcOffset ?: zone, telemetry, turn)
        }
    }
}

/** A smoked-glass panel's content box (the glass itself is baked), with its caption row. */
@Composable
fun Panel(area: Area, title: String?, accent: Color = Palette.mint, trailing: String? = null, marker: (@Composable () -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val (audit, audited) = auditArea()
    Column(Modifier.at(area).then(audited).padding(horizontal = 14.dp, vertical = 10.dp)) {
        CompositionLocalProvider(LocalArea provides audit) {
            if (title != null) {
                Row(Modifier.fillMaxWidth().height(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Txt(title.uppercase(Locale.ROOT), Type.label.copy(color = accent.copy(alpha = 0.9f)))
                    Spacer(Modifier.weight(1f))
                    if (trailing != null) Txt(trailing.uppercase(Locale.ROOT), Type.label.copy(color = Palette.muted))
                    if (marker != null) {
                        Spacer(Modifier.width(10.dp))
                        marker()
                    }
                }
            }
            content()
        }
    }
}

@Composable
private fun Caption(text: String, color: Color = Palette.dim, modifier: Modifier = Modifier) = Txt(text.uppercase(Locale.ROOT), Type.label.copy(color = color), modifier)

// The top band.

@Composable
private fun ClockPanel(time: String, date: String, uptimeSeconds: Long?) {
    Panel(Grid.clock, title = null) {
        Row(verticalAlignment = Alignment.Bottom) {
            val hm = time.substring(0, 5)
            val glyphs = rememberGlyphs(Type.clock)
            val density = LocalDensity.current
            Rolling(
                hm,
                Type.clock,
                with(density) { Modifier.padding(top = 6.dp).size(glyphs.width("00:00").toDp(), glyphs.inkHeight.toDp()) }.then(auditedText(hm)),
                alpha = { i -> if (i == 2) 0.7f else 1f },
            )
            val seconds = ":" + time.substring(6, 8)
            val small = rememberGlyphs(Type.seconds)
            Rolling(seconds, Type.seconds, with(density) { Modifier.padding(start = 6.dp).size(small.width(":00").toDp(), small.inkHeight.toDp()) }.then(auditedText(seconds)))
        }
        Spacer(Modifier.weight(1f))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Txt(date, Type.body)
            Spacer(Modifier.weight(1f))
            Caption("Up", Palette.muted, Modifier.padding(end = 6.dp, bottom = 2.dp))
            Txt(uptimeSeconds?.let(::uptime) ?: "--", Type.value.copy(color = Palette.dim))
        }
    }
}

@Composable
private fun PlayingPanel(track: Track?, telemetry: Telemetry) {
    val title = when {
        track == null -> "Nothing playing"
        track.playing -> "Now playing"
        else -> "Paused"
    }
    Panel(Grid.playing, title = title, accent = if (track?.playing == true) Palette.mint else Palette.muted) {
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Equaliser(track?.playing == true, Modifier.size(20.dp, 18.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Txt(withGlyphs(track?.title ?: "—"), Type.title.copy(color = if (track == null) Palette.muted else Palette.text), shrink = true)
                Spacer(Modifier.height(4.dp))
                val by = listOfNotNull(track?.artists?.joinToString(", ")?.ifEmpty { null }, track?.album).joinToString("  ·  ")
                Txt(withGlyphs(by.ifEmpty { if (track == null) "The PC's players are quiet" else "Unknown artist" }), Type.body, shrink = true)
            }
        }
        Spacer(Modifier.weight(1f))
        PlaybackBar(telemetry.playback, Modifier.fillMaxWidth().height(14.dp))
    }
}

@Composable
private fun AlertsPanel(alerts: List<Alert>, turn: Long) {
    val ordered = alerts.criticalFirst()
    // The panel's width less its padding. More than two lines take turns, the marker in the caption.
    val room = Grid.alerts.width - 28f
    val paging = rememberAlertPaging(ordered, room, lines = 2, gap = 8f, turn = turn, inlineMarker = false)
    val marker: (@Composable () -> Unit)? = if (paging.pages.size > 1) ({ AlertPageMarker(paging, Modifier, Type.label) }) else null
    Panel(Grid.alerts, title = "Alerts", accent = if (alerts.isEmpty()) Palette.mint else (ordered.first().tone.color()), trailing = if (alerts.isEmpty()) "none active" else "${alerts.size} active", marker = marker) {
        Spacer(Modifier.height(8.dp))
        if (alerts.isEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AllClear(Modifier.size(52.dp))
                Spacer(Modifier.width(14.dp))
                Column {
                    Txt("ALL CLEAR", Type.reading.copy(color = Palette.mint, letterSpacing = Type.label.letterSpacing))
                    Spacer(Modifier.height(2.dp))
                    Txt("No alerts from the Host", Type.feed.copy(color = Palette.muted))
                }
            }
        } else {
            AlertStrip(ordered, paging, room = room, lines = 2, gap = 8f, inlineMarker = false)
        }
    }
}

/** The quiet positive: a mint beacon with a slow radar sweep. */
@Composable
fun AllClear(modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    Box(modifier) {
        Spacer(
            Modifier.fillMaxSize().turning(motion, 8.0) {
                val c = Offset(size.width / 2, size.height / 2)
                val r = size.minDimension / 2 - 2.dp.toPx()
                val sweep = Brush.sweepGradient(0f to Color.Transparent, 0.75f to Color.Transparent, 1f to Palette.mint.copy(alpha = 0.35f), center = c)
                onDrawBehind { drawCircle(sweep, r, c) }
            },
        )
        AllClearBeacon(Modifier.fillMaxSize())
    }
}

@Composable
private fun AllClearBeacon(modifier: Modifier) {
    val motion = LocalMotion.current
    Spacer(
        modifier.live {
            val c = Offset(size.width / 2, size.height / 2)
            val r = size.minDimension / 2 - 2.dp.toPx()
            val hair = Stroke(1.dp.toPx())
            onDrawBehind {
                drawCircle(Palette.mint.copy(alpha = 0.16f), r, c, style = hair)
                drawCircle(Palette.mint.copy(alpha = 0.10f), r * 0.6f, c, style = hair)
                val ripple = motion.cycle(3.2)
                val grow = 1f + (r / 4.dp.toPx() - 1f) * ripple
                scale(grow, c) { drawCircle(Palette.mint.copy(alpha = 0.35f * (1f - ripple)), 4.dp.toPx(), c, style = Stroke(1.dp.toPx() / grow)) }
                drawCircle(Palette.mint.copy(alpha = 0.25f), 6.dp.toPx(), c)
                drawCircle(Palette.mint.copy(alpha = 0.6f + 0.3f * motion.breathe(3.2)), 3.5.dp.toPx(), c)
            }
        },
    )
}

/**
 * An alert in its tone: a stadium with a breathing border, a dot (or a triangle when critical)
 * and its text. On [arrival] its fill lifts and settles; one that sweeps in also sends a light
 * along its border, and a critical one a glow that fades over 2 s. Nothing repeats: after
 * that only the border breathes, slower than once in two seconds.
 */
@Composable
fun AlertPill(alert: Alert, arrival: Arrival? = null, maxWidth: Float = Float.POSITIVE_INFINITY, modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    val tone = alert.tone.color()
    val critical = alert.tone == Tone.CRITICAL
    Row(
        modifier
            .height(30.dp)
            .widthIn(max = maxWidth.dp)
            .live {
                val radius = CornerRadius(size.height / 2, size.height / 2)
                val glyph = Path().apply {
                    val cx = 14.dp.toPx()
                    val cy = size.height / 2
                    val s = 4.5.dp.toPx()
                    moveTo(cx, cy - s)
                    lineTo(cx + s, cy + s * 0.8f)
                    lineTo(cx - s, cy + s * 0.8f)
                    close()
                }
                val hair = Stroke(1.dp.toPx())
                onDrawBehind {
                    val age = arrival?.let { (motion.seconds() - it.since).toFloat() } ?: Float.MAX_VALUE
                    // The arrival: the fill lifts to 0.3 and settles to its 0.12 over 0.8 s.
                    val lift = 0.18f * (1f - (age / ARRIVAL_FILL).coerceIn(0f, 1f))
                    drawRoundRect(tone.copy(alpha = 0.12f + lift), cornerRadius = radius)
                    val breath = 0.55f + 0.35f * motion.breathe(if (critical) 2.4 else 3.2)
                    drawRoundRect(tone.copy(alpha = breath), cornerRadius = radius, style = hair)
                    if (arrival?.sweep == true && age < ARRIVAL_SWEEP) {
                        // A short light runs once along the border, left to right.
                        val x = size.width * (age / ARRIVAL_SWEEP)
                        val band = 36.dp.toPx()
                        val light = Brush.horizontalGradient(
                            0f to Color.Transparent, 0.5f to Palette.text.copy(alpha = 0.35f), 1f to Color.Transparent,
                            startX = x - band, endX = x + band,
                        )
                        drawRoundRect(light, cornerRadius = radius, style = Stroke(2.dp.toPx()))
                    }
                    if (critical && arrival?.sweep == true && age < ARRIVAL_GLOW) {
                        // Two wider, fainter strokes stand in for a glow, which 8.1 cannot blur cheaply.
                        val fade = 1f - age / ARRIVAL_GLOW
                        for ((grow, alpha) in GLOW) {
                            val g = grow.dp.toPx()
                            drawRoundRect(
                                tone.copy(alpha = alpha * fade),
                                topLeft = Offset(-g / 2, -g / 2),
                                size = Size(size.width + g, size.height + g),
                                cornerRadius = CornerRadius(radius.x + g / 2, radius.y + g / 2),
                                style = Stroke(g / 2),
                            )
                        }
                    }
                    if (critical) drawPath(glyph, tone) else drawCircle(tone, 3.5.dp.toPx(), Offset(14.dp.toPx(), size.height / 2))
                }
            }
            .padding(start = 26.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Txt(withGlyphs(alert.text), Type.body.copy(color = tone), Modifier.weight(1f, fill = false), shrink = true)
    }
}

/** How long a pill's fill takes to settle, its border light to run, and a critical glow to fade, in seconds. */
private const val ARRIVAL_FILL = 0.8f
private const val ARRIVAL_SWEEP = 0.5f
private const val ARRIVAL_GLOW = 2f

/** The glow's strokes: how much wider than the pill, in dp, and how strong at first. */
private val GLOW = listOf(8f to 0.06f, 4f to 0.12f)

// The instruments band.

/** A hero number drawn from its glide, so the figure and the instrument can never disagree. */
@Composable
private fun HeroNumber(glide: Glide, scale: Float, shown: String, modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    val digits = rememberGlyphs(Type.hero)
    val unit = rememberGlyphs(Type.heroUnit)
    val density = LocalDensity.current
    val gap = with(density) { HERO_UNIT_GAP.toPx() }
    val width = heroWidth(digits, unit, gap)
    Box(
        with(density) { modifier.size(width.toDp(), digits.inkHeight.toDp()) }
            .then(auditedText(shown))
            .live {
                onDrawBehind {
                    // The figure follows its glide frame by frame only while the glide moves.
                    motion.beat()
                    if (glide.moving) motion.frame()
                    val n = if (shown.startsWith("--")) "--" else Math.round(glide.value * scale).coerceIn(0, 100).toString()
                    val w = digits.width(n) + gap + unit.width("%")
                    val x = (size.width - w) / 2
                    digits.drawInk(this, n, x, 0f, Palette.text)
                    unit.draw(this, "%", x + digits.width(n) + gap, digits.inkBaseline - unit.of('%').firstBaseline, Palette.dim)
                }
            },
    )
}

/** Between a hero number and its "%". */
private val HERO_UNIT_GAP = 2.dp

/** The room a hero number takes: "100" and its "%", so it never moves as the load does. */
private fun heroWidth(digits: Glyphs, unit: Glyphs, gap: Float): Float = digits.width("100") + gap + unit.width("%")

private fun percentText(percent: Double?): String = percent?.let { "%.0f%%".format(Locale.ROOT, it) } ?: "--%"

@Composable
private fun CpuPanel(loadPercent: Double?, cores: Int, temperatureCelsius: Double?, limits: Thresholds, telemetry: Telemetry) {
    // The Host's own alert thresholds, so the gauge turns as the CPU's alert does.
    val heat = remember(limits.cpuWarnCelsius, limits.cpuCriticalCelsius) { limits.cpuHeat() }
    val heatTone = heat.tone(temperatureCelsius)
    val tone by rememberUpdatedState(heatTone)
    Panel(Grid.cpu, title = "CPU", trailing = if (cores > 0) "$cores cores" else "cores --") {
        val room = rememberReadoutRoom()
        val density = LocalDensity.current
        Reactor({ telemetry.cores }, cores, telemetry.cpu.glide, telemetry.cpuTemperature.glide, { tone }, Modifier.fillMaxSize(), room = with(density) { room.radius.toDp() }) { free ->
            // The GPU's readout at the GPU's size, set where it sits widest in the free circle. No
            // temperature trace: too short to read in the middle, and the CPU's history graph shows the trend.
            val shift = remember(room, free, density) { with(density) { room.shift(free.toPx()).toDp() } }
            Column(Modifier.offset(y = shift), horizontalAlignment = Alignment.CenterHorizontally) {
                HeroNumber(telemetry.cpu.glide, 100f, percentText(loadPercent))
                Caption("Load", Palette.muted)
                Spacer(Modifier.height(READOUT_GAP))
                Temperature(telemetry.cpuTemperature, temperatureCelsius, heatTone)
            }
        }
    }
}

/** Between a readout's caption and its temperature. */
private val READOUT_GAP = 4.dp

/** The CPU readout's rows in px, each centred under the last, and the radius of the smallest circle that holds them whole. */
private class ReadoutRoom(val rows: List<Size>, val radius: Float) {
    private val height = rows.sumOf { it.height.toDouble() }.toFloat()

    /** How far below the centre of a circle of radius [free] the readout's middle sits, where the circle holds it widest. */
    fun shift(free: Float): Float = (stackTop(rows, free) ?: -height / 2) + height / 2
}

/** The room the CPU readout needs at the GPU readout's sizes: the reactor's rings make it, rather than the text shrinking. */
@Composable
private fun rememberReadoutRoom(): ReadoutRoom {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(density) {
        with(density) {
            val digits = Glyphs(measurer, Type.hero)
            val value = Glyphs(measurer, Type.value)
            val caption = measurer.measure("LOAD", Type.label, maxLines = 1, softWrap = false).size
            val rows = listOf(
                Size(heroWidth(digits, Glyphs(measurer, Type.heroUnit), HERO_UNIT_GAP.toPx()), digits.inkHeight),
                Size(caption.width.toFloat(), caption.height.toFloat()),
                Size(0f, READOUT_GAP.toPx()),
                Size(value.width("100") + value.width(" °C"), value.height),
            )
            // From a radius too small for the widest row to one that holds every row, halved to within a quarter pixel.
            var lo = rows.maxOf { it.width } / 2
            var hi = lo + rows.sumOf { it.height.toDouble() }.toFloat()
            while (hi - lo > 0.25f) {
                val mid = (lo + hi) / 2
                if (stackTop(rows, mid) != null) hi = mid else lo = mid
            }
            // A dp more, so the rows' boxes, rounded out to whole pixels, keep their corners inside too.
            ReadoutRoom(rows, hi + 1.dp.toPx())
        }
    }
}

/**
 * Where the top of [rows], stacked and each centred, can sit (from the centre of a circle of [radius],
 * downward positive) with every row's corners inside the circle, as near the middle of the room as
 * it can; null when no place holds them all.
 */
internal fun stackTop(rows: List<Size>, radius: Float): Float? {
    var lowest = Float.NEGATIVE_INFINITY
    var highest = Float.POSITIVE_INFINITY
    var y = 0f
    for (row in rows) {
        val half = row.width / 2
        if (half > radius) return null
        // The row's top and bottom must both lie within this far of the centre, up or down.
        val reach = sqrt(radius * radius - half * half)
        lowest = max(lowest, -reach - y)
        highest = min(highest, reach - (y + row.height))
        y += row.height
    }
    return if (lowest <= highest) (lowest + highest) / 2 else null
}

/** A temperature counting along with its glide, cyan while it is fine and in its tone once it is hot. */
@Composable
private fun Temperature(reading: dev.cptdawn.cockpit.Reading, celsiusNow: Double?, tone: Tone) {
    val color = if (tone == Tone.OK) Palette.cyan else tone.color()
    Counter(reading.glide, Readout(celsius(celsiusNow), "°C"), { Readout(celsius(it.toDouble()), "°C") }, Readout("100", "°C"), Type.value, Type.value, color = color, unitColor = color, align = TextAlign.Center)
}

/** A temperature's last ten minutes as a slim line under its readout, scaled to the range it moved in. */
@Composable
private fun TemperatureTrace(reading: dev.cptdawn.cockpit.Reading) {
    val series = remember(reading) { listOf(Series(reading.history, reading.glide, Palette.cyan.copy(alpha = 0.7f))) }
    val history = reading.history
    Graph(
        series,
        scale = { max(history.max().orZero() + 2f, history.min().orZero() + 6f) },
        modifier = Modifier.width(52.dp).height(12.dp),
        floor = { history.min().orZero() - 2f },
        fill = false,
        grid = false,
        dot = false,
    )
}

private fun Float.orZero() = if (isNaN()) 0f else this

@Composable
private fun GpuPanel(gpu: Gpu?, limits: Thresholds, telemetry: Telemetry) {
    val heat = remember(limits.gpuWarnCelsius, limits.gpuCriticalCelsius) { limits.gpuHeat() }
    val heatTone = heat.tone(gpu?.temperatureCelsius)
    Panel(Grid.gpu, title = "GPU", accent = Palette.violet, trailing = if (gpu == null) "none" else null) {
        Box(Modifier.fillMaxWidth().height(GAUGE), contentAlignment = Alignment.Center) {
            ArcGauge(telemetry.gpu.glide, Palette.violet, Modifier.fillMaxSize())
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                HeroNumber(telemetry.gpu.glide, 100f, percentText(gpu?.loadPercent))
                Caption("Load", Palette.muted)
                Spacer(Modifier.height(4.dp))
                Temperature(telemetry.gpuTemperature, gpu?.temperatureCelsius, heatTone)
                Spacer(Modifier.height(3.dp))
                TemperatureTrace(telemetry.gpuTemperature)
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Caption("VRAM", modifier = Modifier.padding(bottom = 2.dp))
            Spacer(Modifier.weight(1f))
            val total = gpu?.vramTotalBytes
            val of = " / " + (total?.let(::gib) ?: "--")
            Counter(
                telemetry.vramUsed.glide,
                Readout((gpu?.vramUsedBytes?.let(::gib) ?: "--") + of, "GiB"),
                { Readout(gib(it.toLong()) + of, "GiB") },
                Readout("00.0 / 00.0", "GiB"),
                Type.value,
                align = TextAlign.End,
            )
        }
        Spacer(Modifier.height(6.dp))
        MeterBar(telemetry.vram.glide, { Palette.cyan }, Modifier.fillMaxWidth().height(6.dp))
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth()) {
            Caption("CPU", Palette.mint, Modifier.padding(end = 6.dp))
            Caption("cores", Palette.mint.copy(alpha = 0.5f), Modifier.padding(end = 6.dp))
            Caption("GPU", Palette.violet, Modifier.padding(end = 6.dp))
            Caption("VRAM", Palette.cyan)
            Spacer(Modifier.weight(1f))
            Caption("10 min", Palette.muted)
        }
        Spacer(Modifier.height(6.dp))
        val series = remember(telemetry) {
            listOf(
                Series(telemetry.vram.history, telemetry.vram.glide, Palette.cyan.copy(alpha = 0.8f)),
                Series(telemetry.cpu.history, telemetry.cpu.glide, Palette.mint),
                Series(telemetry.gpu.history, telemetry.gpu.glide, Palette.violet),
            )
        }
        // Behind the CPU's line, each core's own, faint: together a haze as wide as the cores spread.
        val cores = remember(telemetry) { Haze({ telemetry.coreHistories }, Palette.mint.copy(alpha = 0.16f)) }
        Graph(series, { 1f }, Modifier.fillMaxWidth().weight(1f), haze = cores, fill = false)
    }
}

/** The height of the GPU's and memory's gauges, so the twins line up. */
private val GAUGE: Dp = 186.dp

/**
 * RAM as the GPU's twin: a gauge of the share in use with what that is in GiB, then what is still
 * available, and the last ten minutes. It turns amber where the Host's RAM alert arises.
 */
@Composable
private fun MemoryPanel(ram: Ram?, limits: Thresholds, telemetry: Telemetry) {
    val tight = limits.ramTight(ram)
    val ramColor = if (tight) Palette.amber else Palette.mint
    val total = ram?.totalBytes
    Panel(Grid.memory, title = "Memory", trailing = total?.let { gib(it) + " GiB total" } ?: "total --") {
        Box(Modifier.fillMaxWidth().height(GAUGE), contentAlignment = Alignment.Center) {
            ArcGauge(telemetry.ram.glide, ramColor, Modifier.fillMaxSize())
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                HeroNumber(telemetry.ram.glide, 100f, percentText(ram?.let { it.usedBytes * 100.0 / it.totalBytes.coerceAtLeast(1) }))
                Caption("In use", Palette.muted)
                Spacer(Modifier.height(4.dp))
                Counter(
                    telemetry.ramUsed.glide,
                    Readout(ram?.let { gib(it.usedBytes) } ?: "--", "GiB"),
                    { Readout(gib(it.toLong()), "GiB") },
                    Readout("000.0", "GiB"),
                    Type.value,
                    color = ramColor,
                    align = TextAlign.Center,
                )
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Caption("Available", modifier = Modifier.padding(bottom = 2.dp))
            Spacer(Modifier.weight(1f))
            Counter(
                telemetry.ramAvailable.glide,
                Readout(ram?.let { gib(it.availableBytes) } ?: "--", "GiB"),
                { Readout(gib(it.toLong()), "GiB") },
                Readout("000.0", "GiB"),
                Type.value,
                color = if (tight) Palette.amber else Palette.text,
                align = TextAlign.End,
            )
        }
        Spacer(Modifier.height(6.dp))
        MeterBar(telemetry.ram.glide, { ramColor }, Modifier.fillMaxWidth().height(6.dp), sheenPhase = -0.3f)
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth()) {
            Caption("RAM in use", ramColor)
            Spacer(Modifier.weight(1f))
            Caption("10 min", Palette.muted)
        }
        Spacer(Modifier.height(6.dp))
        val ramSeries = remember(telemetry, ramColor) { listOf(Series(telemetry.ram.history, telemetry.ram.glide, ramColor)) }
        Graph(ramSeries, { 1f }, Modifier.fillMaxWidth().weight(1f))
    }
}

/** The value at the top of a rate graph, counting as the graph's [scale] eases, so the label always tells the graph's own top. */
@Composable
private fun ScaleLabel(scale: Glide) {
    fun top(value: Float) = rate(value.toDouble()).let { Readout("max " + it.number, it.unit) }
    Counter(scale, top(scale.target), ::top, Readout("max 00.0", "MB/s"), Type.small, Type.small, align = TextAlign.End)
}

/** One of a pair of rates a [RatePanel] shows: its caption, its colour, and the Snapshot's own number. */
private class Flow(val caption: String, val color: Color, val reading: dev.cptdawn.cockpit.Reading, val bytesPerSecond: Double?)

/**
 * Two rates and their last ten minutes: network down and up, or disk read and write. The rates
 * stand on the left, counting as they glide; the graph takes the rest, scaled to [scale].
 */
@Composable
private fun RatePanel(area: Area, title: String, scale: Glide, first: Flow, second: Flow) {
    Panel(area, title = title, marker = { ScaleLabel(scale) }) {
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth().weight(1f)) {
            Column(Modifier.width(RATE_COLUMN).fillMaxHeight(), verticalArrangement = Arrangement.SpaceEvenly) {
                RateReading(first)
                RateReading(second)
            }
            Spacer(Modifier.width(12.dp))
            val io = remember(first.reading, second.reading) { listOf(Series(first.reading.history, first.reading.glide, first.color), Series(second.reading.history, second.reading.glide, second.color)) }
            Graph(io, { scale.value }, Modifier.weight(1f).fillMaxHeight())
        }
    }
}

/** How wide a [RatePanel]'s rates stand. */
private val RATE_COLUMN: Dp = 104.dp

@Composable
private fun RateReading(flow: Flow) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.size(10.dp, 2.dp).drawBehind { drawRect(flow.color) })
            Spacer(Modifier.width(6.dp))
            Caption(flow.caption, flow.color)
        }
        Spacer(Modifier.height(3.dp))
        Counter(flow.reading.glide, rate(flow.bytesPerSecond), { rate(it.toDouble()) }, Readout("00.0", "MB/s"), Type.reading)
    }
}

@Composable
private fun NetworkPanel(network: Network?, telemetry: Telemetry) {
    RatePanel(
        Grid.network,
        "Network",
        telemetry.networkScale,
        Flow("Down", Palette.cyan, telemetry.receive, network?.receiveBytesPerSecond),
        Flow("Up", Palette.violet, telemetry.transmit, network?.transmitBytesPerSecond),
    )
}

/**
 * Read and write throughput over every disk together, and its history. No storage usage shows
 * here, by the owner's decision on #1 (made on #7): a disk past its full threshold is an alert
 * only. No row per disk either, by the owner's notes on #28: the totals tell the story.
 */
@Composable
private fun DisksPanel(disks: List<Disk>?, telemetry: Telemetry) {
    val total = remember(disks) { disks?.let(::diskTotals) ?: (null to null) }
    RatePanel(
        Grid.disks,
        "Disks",
        telemetry.diskScale,
        Flow("Read", Palette.cyan, telemetry.read, total.first),
        Flow("Write", Palette.violet, telemetry.write, total.second),
    )
}

// The bar feed.

@Composable
private fun FeedPanels(feed: BarFeed?, now: State<Instant>, zone: ZoneId, telemetry: Telemetry, turn: Long) {
    val stale = feed?.stale == true
    val columns = feedColumns(feed?.sections.orEmpty(), Grid.feed.size, stale)
    Grid.feed.forEachIndexed { i, area ->
        val column = columns.getOrNull(i)
        Panel(area, title = null) {
            if (feed == null && i == 0) {
                Caption("Factory", Palette.muted)
                Spacer(Modifier.height(6.dp))
                Txt("No bar feed from the Host yet", Type.feed.copy(color = Palette.muted))
            }
            if (stale && i == 0) {
                Txt("FEED STALE", Type.label.copy(color = Palette.amber))
                Spacer(Modifier.height(4.dp))
            }
            val page = column?.let { pageAt(turn, it.pages.size) } ?: 0
            column?.pages?.get(page)?.forEachIndexed { k, block ->
                if (k > 0) Spacer(Modifier.height(SECTION_GAP))
                SectionHeader(block, stale, zone)
                // Changes only when a reset time changes its form, not each second.
                val resets by remember(block.section, now) { derivedStateOf { resetRoom(block.section, now.value) } }
                val labels = meterLabelWidth(block.section)
                block.rows.forEachIndexed { r, row -> FeedLine(row, now, telemetry.feedMeter(block.index, block.first + r), labels, resets) }
            }
            if (column != null && column.pages.size > 1) {
                Spacer(Modifier.weight(1f))
                Row(Modifier.fillMaxWidth().height(ROW), verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.weight(1f))
                    PageMarker(page, column.pages.size, Type.small, Palette.dim)
                }
            }
        }
    }
}

/** Rows a feed column holds (a section header counts as one), less the gaps between its sections. */
private const val FEED_ROWS = 16

/** A feed row's and a gap's height, in design dp, and a column's room in all. */
private const val ROW_DP = 17f
private const val GAP_DP = 6f
private const val COLUMN_DP = FEED_ROWS * ROW_DP

/**
 * A run of one section's rows as a feed column shows it: a section taller than a column goes on in
 * the next. [index] is the section's place in the feed, [first] its first row's place in the section.
 */
data class FeedBlock(val section: Section, val index: Int, val first: Int, val rows: List<FeedRow>, val continued: Boolean)

/**
 * One feed column, as pages of blocks. Only the last column can have more than one: it then
 * shows them in turn (see [pageAt]), so every row of the feed shows and none is only counted.
 */
data class FeedColumn(val pages: List<List<FeedBlock>>) {
    /** Its first page: all a column that does not page shows. */
    val blocks: List<FeedBlock> get() = pages.first()
}

private val SECTION_GAP: Dp = GAP_DP.dp
private val ROW: Dp = ROW_DP.dp

/**
 * The rows a block's header takes: its title's, and a line of its own for the section's error,
 * stale time and note, which a title's line has no room for beside it. A continued block says only
 * "continued", on its title's line.
 */
private fun headerRows(section: Section, continued: Boolean): Int =
    if (!continued && (section.error != null || section.staleSince != null || section.note != null)) 2 else 1

private val FeedBlock.headerRows: Int get() = headerRows(section, continued)

/** How tall [blocks] stand in a column: each header and row, and the gaps between the blocks. */
private fun heightOf(blocks: List<FeedBlock>): Float = blocks.sumOf { it.headerRows + it.rows.size } * ROW_DP + (blocks.size - 1).coerceAtLeast(0) * GAP_DP

/**
 * The feed's sections in [count] columns of [FEED_ROWS] rows each (a header takes one, the gaps
 * between sections take their share, and a [stale] feed's first column gives a row to its
 * notice), in the factory's order. When whole sections fit,
 * they split where the tallest column is shortest. When they do not, the rows flow on from column
 * to column, a section going on in the next under its header again; what the last column cannot
 * hold goes on in pages of it, each giving a row to its page marker, so no row is ever lost.
 */
fun feedColumns(sections: List<Section>, count: Int, stale: Boolean = false): List<FeedColumn> {
    if (sections.isEmpty() || count <= 0) return emptyList()
    val room = List(count) { if (it == 0 && stale) COLUMN_DP - ROW_DP else COLUMN_DP }
    val whole = sections.mapIndexed { s, section -> FeedBlock(section, s, 0, section.rows, continued = false) }
    val balanced = balance(whole, count)
    if (balanced.withIndex().all { (j, column) -> heightOf(column) <= room[j] }) return balanced.map { FeedColumn(listOf(it)) }
    val flowed = flow(sections, room)
    if (flowed.size <= count) return flowed.map { FeedColumn(listOf(it)) }
    // Paged: the last column's pages each give a row to the marker.
    val paged = flow(sections, room.dropLast(1) + (room.last() - ROW_DP))
    return paged.take(count - 1).map { FeedColumn(listOf(it)) } + FeedColumn(paged.drop(count - 1))
}

/** Whole blocks in at most [count] columns, cut where the tallest column is shortest. */
private fun balance(blocks: List<FeedBlock>, count: Int): List<List<FeedBlock>> {
    val n = blocks.size
    val k = minOf(count, n)
    val cost = blocks.map { it.rows.size + it.headerRows + 0.4 }
    val prefix = DoubleArray(n + 1).also { p -> for (i in 0 until n) p[i + 1] = p[i] + cost[i] }
    // best[j][i]: the least tallest column for the first i blocks in j columns.
    val best = Array(k + 1) { DoubleArray(n + 1) { Double.MAX_VALUE } }
    val cut = Array(k + 1) { IntArray(n + 1) }
    best[0][0] = 0.0
    for (j in 1..k) for (i in j..n) for (m in j - 1 until i) {
        val tallest = maxOf(best[j - 1][m], prefix[i] - prefix[m])
        if (tallest < best[j][i]) {
            best[j][i] = tallest
            cut[j][i] = m
        }
    }
    val out = ArrayList<List<FeedBlock>>()
    var end = n
    for (j in k downTo 1) {
        val start = cut[j][end]
        out.add(0, blocks.subList(start, end))
        end = start
    }
    return out
}

/** Every row in order, filling each column's [room] (in dp) before the next; past the last column, more of its room, as many as it takes. */
private fun flow(sections: List<Section>, room: List<Float>): List<List<FeedBlock>> {
    fun roomOf(column: Int) = room[minOf(column, room.lastIndex)]
    val columns = mutableListOf(ArrayList<FeedBlock>())
    var left = roomOf(0)
    for ((s, section) in sections.withIndex()) {
        var first = 0
        do {
            // A block under another stands a gap below it; a header needs a row under it, unless the section has none.
            var gap = if (columns.last().isEmpty()) 0f else GAP_DP
            val header = headerRows(section, continued = first > 0)
            val need = gap + ROW_DP * (header + if (section.rows.size > first) 1 else 0)
            if (left < need) {
                columns += ArrayList<FeedBlock>()
                left = roomOf(columns.lastIndex)
                gap = 0f
            }
            val take = minOf(section.rows.size - first, ((left - gap) / ROW_DP).toInt() - header)
            columns.last().add(FeedBlock(section, s, first, section.rows.subList(first, first + take), continued = first > 0))
            left -= gap + (header + take) * ROW_DP
            first += take
        } while (first < section.rows.size)
    }
    return columns
}


private val hourMinute = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

@Composable
private fun SectionHeader(block: FeedBlock, feedStale: Boolean, zone: ZoneId) {
    val section = block.section
    val trouble = section.error != null || section.staleSince != null || feedStale
    val dot = when {
        section.error != null -> Palette.crit
        trouble -> Palette.amber
        else -> Palette.mint
    }
    Row(Modifier.fillMaxWidth().height(ROW), verticalAlignment = Alignment.CenterVertically) {
        Spacer(Modifier.size(6.dp).drawBehind { drawCircle(dot.copy(alpha = if (trouble) 1f else 0.7f)) })
        Spacer(Modifier.width(7.dp))
        Txt(section.title.uppercase(Locale.ROOT), Type.label.copy(color = Palette.cyan.copy(alpha = 0.9f)))
        Spacer(Modifier.weight(1f))
        if (block.continued) Txt("continued", Type.small.copy(color = Palette.muted, textAlign = TextAlign.End), Modifier.padding(start = 8.dp))
    }
    if (block.headerRows > 1) {
        val note = listOfNotNull(section.error, section.staleSince?.let { "stale since " + hourMinute.format(it.atZone(zone)) }, section.note).joinToString(" · ")
        Row(Modifier.fillMaxWidth().height(ROW), verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.width(13.dp))
            Txt(withGlyphs(note), Type.small.copy(color = if (trouble) Palette.amber else Palette.muted), shrink = true)
        }
    }
}

/** The width of [section]'s meter labels: its widest label's and a gap, or 52 dp when that is wider, so its bars start together. */
@Composable
private fun meterLabelWidth(section: Section): Dp {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(section.rows, measurer, density) {
        val widest = section.rows.filterIsInstance<FeedRow.Meter>().maxOfOrNull { measurer.measure(withGlyphs(it.label), Type.feed, maxLines = 1, softWrap = false).size.width } ?: 0
        maxOf(METER_LABEL, with(density) { widest.toDp() } + 6.dp)
    }
}

private val METER_LABEL: Dp = 52.dp

@Composable
private fun FeedLine(row: FeedRow, now: State<Instant>, bar: Glide?, labelWidth: Dp, resets: String?) {
    Row(Modifier.fillMaxWidth().height(ROW), verticalAlignment = Alignment.CenterVertically) {
        when (row) {
            is FeedRow.Meter -> {
                Txt(withGlyphs(row.label), Type.feed, Modifier.width(labelWidth))
                val color = row.tone.color()
                // Eases to each Snapshot's value; between them it costs no frame.
                if (bar != null) MeterBar(bar, { color }, Modifier.weight(1f).height(4.dp), sheen = false) else Spacer(Modifier.weight(1f))
                Txt(withGlyphs(countingText(row.text)), Type.feedValue.copy(color = row.tone.color(), textAlign = TextAlign.End), Modifier.padding(start = 8.dp), shrink = true)
                // Every meter of a section keeps the room of its widest reset time, so their values line up.
                val until = row.until
                if (until != null) Countdown(until, now, resets) else if (resets != null) ResetRoom(resets)
            }
            is FeedRow.Text -> {
                Txt(withGlyphs(row.label), Type.feed, shrink = true)
                Spacer(Modifier.weight(1f))
                Txt(withGlyphs(countingText(row.text)), Type.feed.copy(color = if (row.tone == Tone.MUTED) Palette.muted else row.tone.color(), textAlign = TextAlign.End), Modifier.padding(start = 10.dp), shrink = true)
            }
        }
    }
}

/**
 * [text] counting from the last text it showed: a feed value or glance whose quantities change ("3%"
 * to "32%") counts over the gap between Snapshots, as its bar glides; any other change (an identifier
 * such as "#1198" to "#1200") shows at once, as [countText] says. It recomposes only while it counts,
 * and not at all in the live pass, which does not draw it.
 */
@Composable
internal fun countingText(text: String): String {
    if (LocalPass.current == Pass.LIVE) return text
    val motion = LocalMotion.current
    var shown by remember { mutableStateOf(text) }
    LaunchedEffect(text) {
        val from = shown
        if (countText(from, text, 0f) == text) {
            shown = text
            return@LaunchedEffect
        }
        // The bar's own curve: eased over the gap, from rest to rest.
        val ease = Glide()
        ease.aim(1f, over = motion.telemetry.cadence)
        var last = 0L
        while (ease.moving) {
            withFrameNanos { nanos ->
                if (last != 0L) ease.step(((nanos - last) / 1e9f).coerceAtMost(0.1f))
                last = nanos
            }
            shown = countText(from, text, ease.value)
        }
        shown = text
    }
    return shown
}

/** A reset time's form, every digit a 0: "0h 00m 00s" for any time between one hour and a day. */
private fun resetForm(until: Instant, now: Instant): String = countdown(until, now).replace(Regex("[0-9]"), "0")

/** The room the widest reset time among [section]'s meters takes, in the form it reads now; null when none has one. */
private fun resetRoom(section: Section, now: Instant): String? =
    // The face is monospaced: the longest form is the widest.
    section.rows.mapNotNull { (it as? FeedRow.Meter)?.until?.let { until -> resetForm(until, now) } }.maxByOrNull { it.length }

/**
 * A usage window's reset, ticking with the Host's clock: the only part of the feed that changes each
 * second. It takes the room of [room], its section's widest form, so the row moves only when that changes.
 */
@Composable
private fun Countdown(until: Instant, now: State<Instant>, room: String?) {
    val text = countdown(until, now.value)
    val own = resetForm(until, now.value)
    LiveText(text, Type.small, template = if (room != null && room.length > own.length) room else own, modifier = Modifier.padding(start = 6.dp), end = true)
}

/** The room a reset time would take, held by a meter without one. */
@Composable
private fun ResetRoom(template: String) {
    val measurer = rememberTextMeasurer()
    val width = remember(template) { measurer.measure(template, Type.small, maxLines = 1, softWrap = false).size.width }
    Spacer(Modifier.padding(start = 6.dp).width(with(LocalDensity.current) { width.toDp() }))
}

