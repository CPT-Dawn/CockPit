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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.State
import dev.cptdawn.cockpit.Disk
import dev.cptdawn.cockpit.Fans
import dev.cptdawn.cockpit.Gpu
import dev.cptdawn.cockpit.Network
import dev.cptdawn.cockpit.Ram
import dev.cptdawn.cockpit.BarFeed
import dev.cptdawn.cockpit.Docket
import dev.cptdawn.cockpit.Glide
import dev.cptdawn.cockpit.Readout
import dev.cptdawn.cockpit.Runners
import dev.cptdawn.cockpit.Row as FeedRow
import dev.cptdawn.cockpit.Screen
import dev.cptdawn.cockpit.TabletBattery
import dev.cptdawn.cockpit.Section
import dev.cptdawn.cockpit.Telemetry
import dev.cptdawn.cockpit.Thresholds
import dev.cptdawn.cockpit.Tone
import dev.cptdawn.cockpit.celsius
import dev.cptdawn.cockpit.clockText
import dev.cptdawn.cockpit.countText
import dev.cptdawn.cockpit.countdown
import dev.cptdawn.cockpit.dateText
import dev.cptdawn.cockpit.diskTotals
import dev.cptdawn.cockpit.gib
import dev.cptdawn.cockpit.rate
import dev.cptdawn.cockpit.uptime
import dev.cptdawn.cockpit.waited
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Where each panel sits in the 1280x800 design space: layout E's three rows (spec #52). */
object Grid {
    val cpu = Area(14f, 14f, 336f, 340f)
    val gpu = Area(360f, 14f, 270f, 340f)
    val memory = Area(640f, 14f, 260f, 340f)
    val network = Area(910f, 14f, 356f, 165f)
    val disks = Area(910f, 189f, 356f, 165f)
    val docket = Area(14f, 364f, 470f, 284f)
    val harnesses = Area(494f, 364f, 250f, 284f)
    val factory = Area(754f, 364f, 250f, 284f)
    val ci = Area(1014f, 364f, 252f, 284f)
    val clock = Area(14f, 658f, 300f, 128f)
    val deck = Area(324f, 658f, 942f, 128f)
    val all = listOf(cpu, gpu, memory, network, disks, docket, harnesses, factory, ci, clock, deck)

    /** The hero panels, which wear corner brackets. */
    val hero = listOf(cpu, gpu)

    /** Where [spot] sits. */
    fun of(spot: Spot): Area =
        when (spot) {
            Spot.CLOCK -> clock
            Spot.CPU -> cpu
            Spot.GPU -> gpu
            Spot.MEMORY -> memory
            Spot.DISKS -> disks
            Spot.HARNESSES -> harnesses
            Spot.FACTORY -> factory
            Spot.CI -> ci
        }
}

private const val GIB = 1_073_741_824.0

/**
 * The full view, layout E: the PC's stats along the top (the reactor, the GPU and memory as twin
 * gauges, network over disks); the Docket, the harnesses, the factory and CI across the middle; the
 * clock and the sound deck at the foot, nearest the hand.
 *
 * No Alerts panel: an Alert lights what it is about (see [lights]), amber for a warning, red with a
 * halo when critical, and while anything is critical a faint red breathes along the screen's edge.
 * Standby still lists them in words. No glance chips here, by the owner's decision on #1 (made on
 * #6): the glances show on Standby only, and their critical ones reach this view as Alerts. Its
 * rich motion (data-driven plus calm ambient) is the owner's decision on #1 too (made on #7), in
 * place of "no distracting loops"; it stays burn-in safe and never strobes.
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
            val called = readings.called
            val lights = remember(called, feed) { lights(called, feed) }
            // Panels with more than their room hold show it a page at a time, on the Host's clock.
            val turn = pageTurn(readings.time.epochSecond)
            PanelGlows(lights.panels)
            val limits = readings.thresholds
            CpuPanel(readings.cpuLoadPercent, readings.coreLoadPercent?.size ?: 0, readings.cpuTemperatureCelsius, limits, telemetry, readings.fans)
            GpuPanel(readings.gpu, limits, telemetry, readings.fans)
            MemoryPanel(readings.ram, limits, telemetry)
            NetworkPanel(readings.network, telemetry)
            DisksPanel(readings.disks, telemetry)
            DocketPanel(feed?.docket, feed?.stale == true, readings.utcOffset ?: zone)
            FeedPanels(feed, lights, now, readings.utcOffset ?: zone, telemetry, turn)
            ClockPanel(clockText(readings, zone), dateText(readings, zone), readings.uptimeSeconds, readings.tabletBattery)
            SoundDeck(readings.track, readings.sound?.output, readings.sound?.mic, readings.sound?.camera, telemetry)
            if (lights.edge) EdgeLight()
        }
    }
}

/** A smoked-glass panel's content box (the glass itself is baked), with its caption row. */
@Composable
fun Panel(area: Area, title: String?, accent: Color = Palette.mint, trailing: String? = null, marker: (@Composable () -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val (audit, audited) = auditArea()
    // In the still pass each panel records into a layer of its own, so a Snapshot that changes a
    // reading re-records that panel and redraws its patch of the still layer, not the whole screen.
    val own = if (LocalPass.current == Pass.STILL) Modifier.graphicsLayer() else Modifier
    Column(Modifier.at(area).then(own).then(audited).padding(horizontal = 14.dp, vertical = 10.dp)) {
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
private fun ClockPanel(time: String, date: String, uptimeSeconds: Long?, battery: TabletBattery?) {
    Panel(Grid.clock, title = null) {
        Row(verticalAlignment = Alignment.Bottom) {
            val glyphs = rememberGlyphs(Type.clock)
            val density = LocalDensity.current
            Rolling(
                time,
                Type.clock,
                with(density) { Modifier.padding(top = 6.dp).size(glyphs.width("00:00").toDp(), glyphs.inkHeight.toDp()) }.then(auditedText(time)),
                alpha = { i -> if (i == 2) 0.7f else 1f },
            )
            // The tablet's battery beside the clock, level with its foot.
            if (battery != null) Box(Modifier.padding(start = 10.dp, bottom = 6.dp)) { BatteryIcon(battery) }
        }
        Spacer(Modifier.weight(1f))
        // The date over the uptime: side by side they would not fit beside each other at their longest.
        Txt(date, Type.body)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Caption("Up", Palette.muted, Modifier.padding(end = 6.dp, bottom = 2.dp))
            Txt(uptimeSeconds?.let(::uptime) ?: "--", Type.value.copy(color = Palette.dim))
        }
    }
}

/**
 * The tablet's battery as an icon, no percentage: mint while it is fine, amber when warm, red when
 * hot or unhealthy (the tablet's own battery Alerts), with a bolt only while it charges.
 */
@Composable
private fun BatteryIcon(battery: TabletBattery) {
    val color = if (battery.tone == Tone.OK) Palette.mint else battery.tone.color()
    val mark = "battery:" + battery.tone.name.lowercase(Locale.ROOT) + if (battery.charging) ":charging" else ""
    Spacer(
        Modifier.size(26.dp, 13.dp).then(auditedMark(mark)).still {
            val hair = 1.2.dp.toPx()
            val nub = 2.5.dp.toPx()
            val body = Size(size.width - nub - hair, size.height - hair)
            val corner = CornerRadius(2.5.dp.toPx())
            val inset = 2.2.dp.toPx()
            val bolt = Path().apply {
                val cx = body.width / 2 + hair / 2
                val h = size.height
                moveTo(cx + 1.6.dp.toPx(), h * 0.14f)
                lineTo(cx - 3.2.dp.toPx(), h * 0.56f)
                lineTo(cx - 0.2.dp.toPx(), h * 0.56f)
                lineTo(cx - 1.6.dp.toPx(), h * 0.86f)
                lineTo(cx + 3.2.dp.toPx(), h * 0.44f)
                lineTo(cx + 0.2.dp.toPx(), h * 0.44f)
                close()
            }
            onDrawBehind {
                drawRoundRect(color.copy(alpha = 0.9f), topLeft = Offset(hair / 2, hair / 2), size = body, cornerRadius = corner, style = Stroke(hair))
                drawRoundRect(color.copy(alpha = 0.85f), topLeft = Offset(inset, inset), size = Size(body.width + hair - 2 * inset, body.height + hair - 2 * inset), cornerRadius = CornerRadius(1.dp.toPx()))
                drawRoundRect(color.copy(alpha = 0.9f), topLeft = Offset(size.width - nub, size.height * 0.3f), size = Size(nub, size.height * 0.4f), cornerRadius = CornerRadius(1.dp.toPx()))
                if (battery.charging) drawPath(bolt, Palette.void)
            }
        },
    )
}

/**
 * The Docket: the owner's open issues and PRs in counts, from the feed v3. Yours (mint) against
 * Agents' (cyan), each with its parts and today's opened and closed counts; a split bar of the
 * parts; the busiest repos as tiles down the rest of the panel, by name ([chipLabels]), each with its
 * share as a bar; Parked muted in the caption. Never amber or red for a
 * count, as a pile of work is no Alert: a stale Docket says why and since when in its note, and its
 * counts fade. A feed without a Docket (v1 or v2) leaves it waiting for the factory.
 */
@Composable
private fun DocketPanel(docket: Docket?, feedStale: Boolean, zone: ZoneId) {
    val counts = docket?.counts
    Panel(Grid.docket, title = "Docket", trailing = counts?.let { "${it.parked} parked" }) {
        if (docket == null) {
            Spacer(Modifier.weight(1f))
            Txt("Waiting for the factory", Type.body.copy(color = Palette.muted), Modifier.align(Alignment.CenterHorizontally))
            Spacer(Modifier.weight(1f))
            return@Panel
        }
        val notes = listOfNotNull(docket.error, docket.staleSince?.let { "stale since " + hourMinute.format(it.atZone(zone)) }, "feed stale".takeIf { feedStale })
        if (notes.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                for (note in notes) Txt(note, Type.small.copy(color = Palette.amber))
            }
        }
        if (counts == null) {
            Spacer(Modifier.weight(1f))
            Txt("No counts yet", Type.body.copy(color = Palette.muted), Modifier.align(Alignment.CenterHorizontally))
            Spacer(Modifier.weight(1f))
            return@Panel
        }
        val fade = if (notes.isEmpty()) 1f else STALE_FADE
        val yours = counts.yours
        val agents = counts.agents
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth()) {
            DocketGroup("Yours", yours.total, listOf("${yours.triage} triage", "${yours.build} build", "${yours.review} review"), Palette.mint, fade, end = false)
            Spacer(Modifier.weight(1f))
            Spacer(Modifier.width(SIDE_GAP))
            DocketGroup("Agents'", agents.total, listOfNotNull("${agents.waiting} waiting", agents.inProgress?.let { "$it in progress" }), Palette.cyan, fade, end = true)
        }
        // Today's counts under each side, the word between them once.
        Row(Modifier.fillMaxWidth().padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            val today = Type.small.copy(color = Palette.dim.copy(alpha = fade))
            Txt("${yours.openedToday} opened · ${yours.closedToday} closed", today)
            Spacer(Modifier.weight(1f))
            Spacer(Modifier.width(SIDE_GAP))
            Caption("Today", Palette.muted)
            Spacer(Modifier.width(SIDE_GAP))
            Spacer(Modifier.weight(1f))
            Txt("${agents.openedToday} opened · ${agents.closedToday} closed", today)
        }
        Spacer(Modifier.height(8.dp))
        SplitBar(listOf(yours.triage, yours.build, yours.review), listOfNotNull(agents.waiting, agents.inProgress), fade)
        Spacer(Modifier.height(10.dp))
        // The tiles share the room the panel has left, so a Docket of short names fills it and one of long names still fits.
        val most = counts.repos.maxOfOrNull { it.yours + it.agents } ?: 0
        val countWidth = countWidth(counts.repos)
        Column(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(TILE_GAP)) {
            for ((repo, label) in counts.repos.zip(chipLabels(counts.repos.map { it.repo }))) {
                RepoTile(repo, label, most, countWidth, fade, Modifier.weight(1f, fill = false).heightIn(max = TILE_MOST).fillMaxHeight())
            }
        }
    }
}

/** The gap between two repo tiles, and the tallest a tile stands when the panel has room to spare. */
private val TILE_GAP = 4.dp
private val TILE_MOST = 48.dp

/** The room the widest count among [repos] takes, so every tile's counts stand in two columns. */
@Composable
private fun countWidth(repos: List<Docket.Repo>): Dp {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val digits = repos.maxOfOrNull { maxOf(it.yours, it.agents).toString().length } ?: 1
    return remember(digits, measurer, density) { with(density) { measurer.measure("0".repeat(digits), Type.small, maxLines = 1, softWrap = false).size.width.toDp() } }
}

/** The least room between Yours' side of the Docket and Agents'. */
private val SIDE_GAP = 12.dp

/** How much a stale Docket's counts fade: still readable, plainly not live. */
private const val STALE_FADE = 0.55f

private val docketNumber = Type.hero.copy(fontSize = 34.sp)

/** One side of the Docket: its caption, its total large, and its parts beside it; Agents' mirrors Yours from the [end]. */
@Composable
private fun DocketGroup(caption: String, total: Int, parts: List<String>, accent: Color, fade: Float, end: Boolean) {
    Column(horizontalAlignment = if (end) Alignment.End else Alignment.Start) {
        Caption(caption, accent.copy(alpha = 0.9f * fade))
        Row(verticalAlignment = Alignment.CenterVertically) {
            val number = @Composable { Txt(total.toString(), docketNumber.copy(color = accent.copy(alpha = fade))) }
            val list = @Composable {
                Column(horizontalAlignment = if (end) Alignment.End else Alignment.Start) {
                    for (part in parts) Txt(part, Type.small.copy(color = accent.copy(alpha = 0.8f * fade)))
                }
            }
            if (end) {
                list()
                Spacer(Modifier.width(10.dp))
                number()
            } else {
                number()
                Spacer(Modifier.width(10.dp))
                list()
            }
        }
    }
}

/**
 * The Docket's parts as one bar: Yours' from the left in mint, Agents' after them in cyan, each part
 * a shade of its side, as wide as its share. Empty, it is a faint track.
 */
@Composable
private fun SplitBar(yours: List<Int>, agents: List<Int>, fade: Float) {
    val parts = yours.mapIndexed { i, n -> n to Palette.mint.copy(alpha = SHADES[i]) } + agents.mapIndexed { i, n -> n to Palette.cyan.copy(alpha = SHADES.reversed().drop(1)[i]) }
    val name = "docket:bar:" + yours.joinToString(",") + ":" + agents.joinToString(",")
    Spacer(
        Modifier.fillMaxWidth().height(6.dp).then(auditedMark(name)).still {
            val gap = 2.dp.toPx()
            val corner = CornerRadius(3.dp.toPx())
            val shown = parts.filter { it.first > 0 }
            val total = shown.sumOf { it.first }.toFloat()
            onDrawBehind {
                drawRoundRect(Palette.faint, cornerRadius = corner)
                val room = size.width - gap * (shown.size - 1).coerceAtLeast(0)
                var x = 0f
                for ((n, color) in shown) {
                    val w = room * n / total
                    drawRoundRect(color.copy(alpha = color.alpha * fade), topLeft = Offset(x, 0f), size = Size(w, size.height), cornerRadius = corner)
                    x += w + gap
                }
            }
        },
    )
}

/** Each part's shade, strongest first: Yours' triage, build and review; Agents' in progress, then waiting. */
private val SHADES = listOf(1f, 0.7f, 0.45f)

/**
 * Each repo's chip label, for [repos] as owner/name: its bare name, or owner/name where another of
 * them shares the name, so two chips never read alike. GitHub's names ignore case, and so does this.
 */
private fun chipLabels(repos: List<String>): List<String> {
    val name = { repo: String -> repo.substringAfter('/').lowercase() }
    val shared = repos.groupingBy(name).eachCount()
    return repos.map { if (shared.getValue(name(it)) > 1) it else it.substringAfter('/') }
}

/**
 * One of the busiest repos, as wide as the panel: its [label] ([chipLabels]), then its Yours and
 * Agents' counts, each [countWidth] wide. The tile fills from its start like a bar, Yours' share in
 * mint then Agents' in cyan, as far as its counts are of [most], the busiest repo's; the fill takes
 * no room of its own, so a long label still wraps rather than being cut.
 */
@Composable
private fun RepoTile(repo: Docket.Repo, label: String, most: Int, countWidth: Dp, fade: Float, modifier: Modifier) {
    Row(
        modifier.fillMaxWidth().then(auditedMark("docket:repo:" + repo.repo + ":" + repo.yours + ":" + repo.agents)).still {
            val corner = CornerRadius(4.dp.toPx())
            val edge = 2.dp.toPx()
            val shape = Path().apply { addRoundRect(androidx.compose.ui.geometry.RoundRect(0f, 0f, size.width, size.height, corner)) }
            onDrawBehind {
                drawRoundRect(Palette.faint.copy(alpha = 0.6f), cornerRadius = corner)
                if (most <= 0) return@onDrawBehind
                val yours = size.width * repo.yours / most
                val agents = size.width * repo.agents / most
                // Inside the tile's rounded corners: a faint wash under the words, and a bright line along its foot.
                clipPath(shape) {
                    for ((from, width, color) in listOf(Triple(0f, yours, Palette.mint), Triple(yours, agents, Palette.cyan))) {
                        if (width <= 0f) continue
                        drawRect(color.copy(alpha = 0.10f * fade), topLeft = Offset(from, 0f), size = Size(width, size.height))
                        drawRect(color.copy(alpha = 0.75f * fade), topLeft = Offset(from, size.height - edge), size = Size(width, edge))
                    }
                }
            }
        }.padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Txt(label, Type.small.copy(color = Palette.dim.copy(alpha = fade)), Modifier.weight(1f), lines = 3)
        Spacer(Modifier.width(10.dp))
        Txt(repo.yours.toString(), Type.small.copy(color = Palette.mint.copy(alpha = fade), textAlign = TextAlign.End), Modifier.width(countWidth))
        Spacer(Modifier.width(10.dp))
        Txt(repo.agents.toString(), Type.small.copy(color = Palette.cyan.copy(alpha = fade), textAlign = TextAlign.End), Modifier.width(countWidth))
    }
}

// The Alerts' glows.

/** Each lit panel's edge in its tone: amber for a warning, red with a halo when critical. Still: it changes only with the Alerts. */
@Composable
private fun PanelGlows(panels: Map<Spot, Tone>) {
    for ((spot, tone) in panels) {
        val color = tone.color()
        val critical = tone == Tone.CRITICAL
        Spacer(
            Modifier.at(Grid.of(spot)).then(auditedMark("glow:" + spot.name.lowercase(Locale.ROOT) + ":" + tone.name.lowercase(Locale.ROOT), contained = false)).still {
                val radius = 12.dp.toPx()
                val edge = 1.5.dp.toPx()
                onDrawBehind {
                    if (critical) {
                        // Wider, fainter strokes outside the edge stand in for a halo, which 8.1 cannot blur cheaply.
                        for ((grow, alpha) in HALO) {
                            val g = grow.dp.toPx()
                            drawRoundRect(color.copy(alpha = alpha), topLeft = Offset(-g / 2, -g / 2), size = Size(size.width + g, size.height + g), cornerRadius = CornerRadius(radius + g / 2), style = Stroke(g / 2))
                        }
                    }
                    drawRoundRect(color.copy(alpha = if (critical) 0.85f else 0.7f), topLeft = Offset(edge / 2, edge / 2), size = Size(size.width - edge, size.height - edge), cornerRadius = CornerRadius(radius), style = Stroke(edge))
                }
            },
        )
    }
}

/** A critical panel's halo: how much wider than the panel each stroke stands, in dp, and how strong. */
private val HALO = listOf(16f to 0.05f, 9f to 0.08f, 4f to 0.14f)

/** How far in from the screen's edge its light fades out, in design dp. */
private const val EDGE_BAND = 28f

/** A faint red breathing along the screen's edge while anything is critical (see [edgeGlow]); only it moves, in the live pass. */
@Composable
private fun EdgeLight() {
    val motion = LocalMotion.current
    Spacer(
        Modifier.fillMaxSize().then(auditedMark("edge", contained = false)).live {
            val band = EDGE_BAND.dp.toPx()
            val red = Palette.crit
            val top = Brush.verticalGradient(listOf(red, Color.Transparent), startY = 0f, endY = band)
            val bottom = Brush.verticalGradient(listOf(Color.Transparent, red), startY = size.height - band, endY = size.height)
            val left = Brush.horizontalGradient(listOf(red, Color.Transparent), startX = 0f, endX = band)
            val right = Brush.horizontalGradient(listOf(Color.Transparent, red), startX = size.width - band, endX = size.width)
            onDrawBehind {
                val alpha = edgeGlow(motion.seconds())
                drawRect(top, size = Size(size.width, band), alpha = alpha)
                drawRect(bottom, topLeft = Offset(0f, size.height - band), size = Size(size.width, band), alpha = alpha)
                drawRect(left, size = Size(band, size.height), alpha = alpha)
                drawRect(right, topLeft = Offset(size.width - band, 0f), size = Size(band, size.height), alpha = alpha)
            }
        },
    )
}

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
private fun CpuPanel(loadPercent: Double?, cores: Int, temperatureCelsius: Double?, limits: Thresholds, telemetry: Telemetry, fans: Fans?) {
    // The Host's own alert thresholds, so the gauge turns as the CPU's alert does.
    val heat = remember(limits.cpuWarnCelsius, limits.cpuCriticalCelsius) { limits.cpuHeat() }
    val heatTone = heat.tone(temperatureCelsius)
    val tone by rememberUpdatedState(heatTone)
    Panel(Grid.cpu, title = "CPU", trailing = if (cores > 0) "$cores cores" else "cores --") {
        val room = rememberReadoutRoom()
        val density = LocalDensity.current
        // A PC with fan control ends the panel in its CPU fan's bay.
        val dial = if (fans == null) Modifier.fillMaxSize() else Modifier.fillMaxWidth().weight(1f)
        Reactor({ telemetry.cores }, cores, telemetry.cpu.glide, telemetry.cpuTemperature.glide, { tone }, dial, room = with(density) { room.radius.toDp() }) { free ->
            // The GPU's readout at the GPU's size, with its temperature trace, set where it sits widest in the free circle.
            val shift = remember(room, free, density) { with(density) { room.shift(free.toPx()).toDp() } }
            LoadReadout(telemetry.cpu, loadPercent, telemetry.cpuTemperature, temperatureCelsius, heatTone, "cpu-temperature", Modifier.offset(y = shift))
        }
        if (fans != null) FanBay("cpu", fans.cpuRpm, fans, Palette.mint)
    }
}

/**
 * The CPU's and the GPU's readout alike: the [load] large over its caption, then the [temperature]
 * in its [tone] and its trace, marked [trace] for a test's audit. [ReadoutRoom] measures the same rows.
 */
@Composable
private fun LoadReadout(load: dev.cptdawn.cockpit.Reading, loadPercent: Double?, temperature: dev.cptdawn.cockpit.Reading, celsiusNow: Double?, tone: Tone, trace: String, modifier: Modifier = Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        HeroNumber(load.glide, 100f, percentText(loadPercent))
        Caption("Load", Palette.muted)
        Spacer(Modifier.height(READOUT_GAP))
        Temperature(temperature, celsiusNow, tone)
        Spacer(Modifier.height(TRACE_GAP))
        TemperatureTrace(temperature, trace)
    }
}

/** Between a readout's caption and its temperature. */
private val READOUT_GAP = 4.dp

/** Between a temperature and its trace. */
private val TRACE_GAP = 3.dp

/** A temperature trace's size under its readout. */
private val TRACE_WIDTH = 52.dp
private val TRACE_HEIGHT = 12.dp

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
                Size(0f, TRACE_GAP.toPx()),
                Size(TRACE_WIDTH.toPx(), TRACE_HEIGHT.toPx()),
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

/** A temperature's last five minutes as a slim line under its readout, scaled to the range it moved in; [name] marks it for a test's audit. */
@Composable
private fun TemperatureTrace(reading: dev.cptdawn.cockpit.Reading, name: String) {
    val series = remember(reading) { listOf(Series(reading.history, reading.glide, Palette.cyan.copy(alpha = 0.7f))) }
    val history = reading.history
    Graph(
        series,
        scale = { max(history.max().orZero() + 2f, history.min().orZero() + 6f) },
        modifier = Modifier.width(TRACE_WIDTH).height(TRACE_HEIGHT).then(auditedMark("trace:$name")),
        floor = { history.min().orZero() - 2f },
        fill = false,
        grid = false,
        dot = false,
    )
}

private fun Float.orZero() = if (isNaN()) 0f else this

@Composable
private fun GpuPanel(gpu: Gpu?, limits: Thresholds, telemetry: Telemetry, fans: Fans?) {
    val heat = remember(limits.gpuWarnCelsius, limits.gpuCriticalCelsius) { limits.gpuHeat() }
    val heatTone = heat.tone(gpu?.temperatureCelsius)
    Panel(Grid.gpu, title = "GPU", accent = Palette.violet, trailing = if (gpu == null) "none" else null) {
        Box(Modifier.fillMaxWidth().height(GAUGE), contentAlignment = Alignment.Center) {
            ArcGauge(telemetry.gpu.glide, Palette.violet, Modifier.fillMaxSize())
            LoadReadout(telemetry.gpu, gpu?.loadPercent, telemetry.gpuTemperature, gpu?.temperatureCelsius, heatTone, "gpu-temperature")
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
            Caption("5 min", Palette.muted)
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
        if (fans != null) {
            Spacer(Modifier.height(4.dp))
            FanBay("gpu", fans.gpuRpm, fans, Palette.violet)
        }
    }
}

/** The height of the GPU's and memory's gauges, so the twins line up. */
private val GAUGE: Dp = 186.dp

/**
 * RAM as the GPU's twin: a gauge of the share in use with what that is in GiB, then what is still
 * available, and the last five minutes. It turns amber where the Host's RAM alert arises.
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
            Caption("5 min", Palette.muted)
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
 * Two rates and their last five minutes: network down and up, or disk read and write. The rates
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

/** The feed's panels, each showing its sections a page at a time. */
@Composable
private fun FeedPanels(feed: BarFeed?, lights: Lights, now: State<Instant>, zone: ZoneId, telemetry: Telemetry, turn: Long) {
    val places = remember(feed) { feedPlaces(feed?.sections.orEmpty().map(::withGreenCount)) }
    FeedPanel(Spot.HARNESSES, "Harnesses", feed, places[Spot.HARNESSES].orEmpty(), lights, now, zone, telemetry, turn)
    FeedPanel(Spot.FACTORY, "Factory", feed, places[Spot.FACTORY].orEmpty(), lights, now, zone, telemetry, turn)
    FeedPanel(Spot.CI, "CI", feed, places[Spot.CI].orEmpty(), lights, now, zone, telemetry, turn)
}

@Composable
private fun FeedPanel(spot: Spot, name: String, feed: BarFeed?, sections: List<IndexedValue<Section>>, lights: Lights, now: State<Instant>, zone: ZoneId, telemetry: Telemetry, turn: Long) {
    val stale = feed?.stale == true
    val area = Grid.of(spot)
    val tight = rememberFeedFit(area.width - 2 * 14f, tallMeters = false)
    val roomy = rememberFeedFit(area.width - 2 * 14f, tallMeters = true)
    // The harnesses' meters stand tall, each bar as wide as the panel, while that fits one page; with more to show they close up again.
    val (fit, pages) = remember(spot, sections, stale, tight, roomy) {
        val tall = if (spot == Spot.HARNESSES) feedPages(sections, stale, roomy) else null
        if (tall != null && tall.size <= 1) roomy to tall else tight to feedPages(sections, stale, tight)
    }
    Panel(area, title = null) {
        if (sections.isEmpty()) {
            Row(Modifier.fillMaxWidth().height(ROW), verticalAlignment = Alignment.CenterVertically) { Caption(name, Palette.muted) }
            Row(Modifier.fillMaxWidth().height(ROW), verticalAlignment = Alignment.CenterVertically) {
                Txt(if (feed == null) "No bar feed from the Host yet" else "Nothing in the feed", Type.feed.copy(color = Palette.muted))
            }
        }
        if (stale) {
            Row(Modifier.fillMaxWidth().height(ROW), verticalAlignment = Alignment.CenterVertically) { Txt("FEED STALE", Type.label.copy(color = Palette.amber)) }
        }
        val page = pageAt(turn, pages.size)
        pages.getOrNull(page)?.forEachIndexed { k, block ->
            if (k > 0) Spacer(Modifier.height(SECTION_GAP))
            SectionHeader(block, stale, zone, lights.sections[block.index], fit)
            if (!block.continued) CiCounts(block.section, now, stale)
            // Changes only when a reset time changes its form, not each minute.
            val resets by remember(block.section, now) { derivedStateOf { resetRoom(block.section, now.value) } }
            val labels = meterLabelWidth(block.section)
            block.rows.forEachIndexed { r, row ->
                val at = block.first + r
                FeedLine(row, now, telemetry.feedMeter(block.index, at), labels, resets, lights.rows[block.index to at], block.section.id, fit.row(row))
            }
        }
        if (pages.size > 1) {
            Spacer(Modifier.weight(1f))
            Row(Modifier.fillMaxWidth().height(ROW), verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.weight(1f))
                PageMarker(page, pages.size, Type.small, Palette.dim)
            }
        }
    }
}

/**
 * [section] with its count of green repos (the feed v3's CI) as a quiet line under its rows: "31
 * others green" ("none green") under the red and unknown ones, "all 31 green" ("no repos watched")
 * alone. Added after the feed's own rows, so their places (which Alerts light) stay as they are.
 */
private fun withGreenCount(section: Section): Section {
    // A system that is up has no row, so a Systems section with none and no error is every system up.
    if (section.id == "systems" && section.rows.isEmpty() && section.error == null) return section.copy(rows = listOf(FeedRow.Quiet("all up")))
    val green = section.green ?: return section
    val line = when {
        section.rows.isNotEmpty() -> if (green == 0) "none green" else "$green others green"
        green == 0 -> "no repos watched"
        else -> "all $green green"
    }
    return section.copy(rows = section.rows + FeedRow.Quiet(line))
}

/** A feed row's and a gap's height, in design dp. */
private const val ROW_DP = 17f
private const val GAP_DP = 6f

/** The room a feed panel has for its sections, in design dp: its height less its padding. */
private const val PANEL_DP = 284f - 2 * 10f

/**
 * A run of one section's rows as a feed panel shows it: a section taller than a page goes on in
 * the next. [index] is the section's place in the feed, [first] its first row's place in the section.
 */
data class FeedBlock(val section: Section, val index: Int, val first: Int, val rows: List<FeedRow>, val continued: Boolean)

private val SECTION_GAP: Dp = GAP_DP.dp
private val ROW: Dp = ROW_DP.dp

/**
 * How many lines a text row takes: one, its [label] and its value side by side ([value] 0), or when
 * they do not fit, its label's lines over its value's, so a long one wraps rather than being cut.
 */
data class Lines(val label: Int, val value: Int) {
    val total: Int get() = label + value
}

private val ONE_LINE = Lines(1, 0)

/** A meter standing tall: its label, value and reset time over its bar. */
private val TWO_LINES = Lines(1, 1)

/**
 * The most lines a wrapped label, value and header note take: a row at its most (twelve) under a
 * continued header fills the thirteen lines of a stale feed's paged panel, and a header at its
 * most (ten) fits one too. CI's counts stand only under the feed v3's notes, which are fixed and take a line each. GitHub's longest repository name, in its widest letters, takes eight.
 */
private const val LABEL_LINES = 10
private const val VALUE_LINES = 2
private const val NOTE_LINES = 3

/** How many lines each text of a feed panel takes at its width; one each by default, where nothing is measured. */
open class FeedFit {
    open fun row(row: FeedRow): Lines = ONE_LINE

    open fun note(text: String): Int = 1
}

/** The lines under a section's title: its error, stale time and note, each in as many lines as it takes. */
private fun notes(section: Section, stale: (Instant) -> String): List<String> = listOfNotNull(section.error, section.staleSince?.let(stale), section.note)

/** A stale time's widest form, for measuring before a zone formats it. */
private fun staleTemplate(at: Instant) = "stale since 00:00"

/**
 * The rows a block's header takes: its title's, and the lines of the section's error, stale time
 * and note, each on its own, as a narrow panel has no room for them side by side, and under them
 * CI's counts ([countRows]). A continued block says only "continued", on its title's line.
 */
private fun headerRows(section: Section, continued: Boolean, fit: FeedFit): Int =
    if (continued) 1 else 1 + notes(section, ::staleTemplate).sumOf { fit.note(it) } + countRows(section)

/** The rows CI's counts take under its header: two for the runners' slots, three for the jobs. */
private fun countRows(section: Section): Int = (if (section.runners != null) RUNNER_ROWS else 0) + (if (section.jobs != null) JOB_ROWS else 0)

private const val RUNNER_ROWS = 2
private const val JOB_ROWS = 3

/** How tall [blocks] stand in a panel: each header and row, and the gaps between the blocks. */
private fun heightOf(blocks: List<FeedBlock>, fit: FeedFit): Float =
    blocks.sumOf { block -> headerRows(block.section, block.continued, fit) + block.rows.sumOf { fit.row(it).total } } * ROW_DP + (blocks.size - 1).coerceAtLeast(0) * GAP_DP

/**
 * A feed panel's [sections] (each with its place in the feed) as pages of blocks, in order: one
 * page when they fit whole, else the rows flow on from page to page, a section going on under its
 * header again, each page giving a row to its page marker, so no row is ever lost. A [stale]
 * feed's panels give a row to its notice. [fit] says how many lines each text takes.
 */
fun feedPages(sections: List<IndexedValue<Section>>, stale: Boolean = false, fit: FeedFit = FeedFit()): List<List<FeedBlock>> {
    if (sections.isEmpty()) return emptyList()
    val room = PANEL_DP - if (stale) ROW_DP else 0f
    val whole = sections.map { (s, section) -> FeedBlock(section, s, 0, section.rows, continued = false) }
    if (heightOf(whole, fit) <= room) return listOf(whole)
    return flow(sections, room - ROW_DP, fit)
}

/** Every row in order, filling each page's [room] (in dp) before the next. */
private fun flow(sections: List<IndexedValue<Section>>, room: Float, fit: FeedFit): List<List<FeedBlock>> {
    val pages = mutableListOf(ArrayList<FeedBlock>())
    var left = room
    fun tall(row: FeedRow) = fit.row(row).total * ROW_DP
    for ((s, section) in sections) {
        var first = 0
        var started = false
        do {
            // A block under another stands a gap below it; a header needs its next row under it, unless the section has none.
            var gap = if (pages.last().isEmpty()) 0f else GAP_DP
            val header = headerRows(section, continued = started, fit) * ROW_DP
            if (pages.last().isNotEmpty() && left < gap + header + (section.rows.getOrNull(first)?.let(::tall) ?: 0f)) {
                pages += ArrayList<FeedBlock>()
                left = room
                gap = 0f
            }
            val fresh = pages.last().isEmpty()
            left -= gap + header
            var end = first
            // Past the line limits a row could outgrow even a page of its own: it goes there anyway, so the flow moves on.
            while (end < section.rows.size && (tall(section.rows[end]) <= left || (fresh && started && end == first))) {
                left -= tall(section.rows[end])
                end++
            }
            pages.last().add(FeedBlock(section, s, first, section.rows.subList(first, end), continued = started))
            started = true
            // A row too tall for what is left under a long header goes on the next page, under its header again.
            if (end == first && end < section.rows.size) left = -1f
            first = end
        } while (first < section.rows.size)
    }
    return pages
}

/** The gap between a text row's label and its value, and the indent of a header's notes. */
private val VALUE_GAP: Dp = 10.dp
private val NOTE_INDENT: Dp = 13.dp

/** How many rows' lines a feed panel keeps: more than a feed shows at once, so each is measured once while it stays. */
internal const val FIT_ROWS = 256

/** The last [most] values by key; once full, the one used longest ago goes. */
internal class Recent<K, V>(private val most: Int) {
    private val values = object : LinkedHashMap<K, V>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>): Boolean = size > most
    }

    val size: Int get() = values.size

    fun getOrPut(key: K, make: () -> V): V = values.getOrPut(key, make)
}

/**
 * Measures a feed panel's texts at its [width] (in dp, less its padding), each row once while it is
 * among the last [FIT_ROWS]. With [tallMeters] a meter takes two lines, its bar under its label.
 */
private class TextFit(private val measurer: TextMeasurer, density: Density, width: Float, private val tallMeters: Boolean) : FeedFit() {
    private val room = with(density) { width.dp.roundToPx() }
    private val gap = with(density) { VALUE_GAP.roundToPx() }
    private val noteRoom = with(density) { (width.dp - NOTE_INDENT).roundToPx() }
    private val rows = Recent<FeedRow, Lines>(FIT_ROWS)

    private fun width(text: String, style: TextStyle) = measurer.measure(withGlyphs(text), style, maxLines = 1, softWrap = false).size.width

    private fun lines(text: String, style: TextStyle, room: Int, most: Int) =
        measurer.measure(withGlyphs(text), style, softWrap = true, constraints = Constraints(maxWidth = room)).lineCount.coerceIn(1, most)

    override fun row(row: FeedRow): Lines =
        when {
            row is FeedRow.Meter && tallMeters -> TWO_LINES
            row !is FeedRow.Text -> ONE_LINE
            else -> rows.getOrPut(row) {
                if (width(row.label, Type.feed) + gap + width(row.text, Type.feed) <= room) ONE_LINE else Lines(lines(row.label, Type.feed, room, LABEL_LINES), lines(row.text, Type.feed, room, VALUE_LINES))
            }
        }

    override fun note(text: String): Int = if (width(text, Type.small) <= noteRoom) 1 else lines(text, Type.small, noteRoom, NOTE_LINES)
}

/** How a feed panel [width] dp wide inside its padding fits its texts, its meters tall or not. */
@Composable
private fun rememberFeedFit(width: Float, tallMeters: Boolean): FeedFit {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(width, tallMeters, measurer, density) { TextFit(measurer, density, width, tallMeters) }
}

private val hourMinute = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

@Composable
private fun SectionHeader(block: FeedBlock, feedStale: Boolean, zone: ZoneId, lit: Tone?, fit: FeedFit) {
    val section = block.section
    val trouble = section.error != null || section.staleSince != null || feedStale
    val dot = when {
        lit != null -> lit.color()
        section.error != null -> Palette.crit
        trouble -> Palette.amber
        else -> Palette.mint
    }
    // A lit section's title takes its Alert's tone.
    val mark = if (lit == null) Modifier else auditedMark("glow:section:" + section.id + ":" + lit.name.lowercase(Locale.ROOT))
    Row(Modifier.fillMaxWidth().height(ROW).then(mark), verticalAlignment = Alignment.CenterVertically) {
        Spacer(Modifier.size(6.dp).drawBehind { drawCircle(dot.copy(alpha = if (trouble || lit != null) 1f else 0.7f)) })
        Spacer(Modifier.width(7.dp))
        Txt(section.title.uppercase(Locale.ROOT), Type.label.copy(color = lit?.color() ?: Palette.cyan.copy(alpha = 0.9f)))
        Spacer(Modifier.weight(1f))
        if (block.continued) Txt("continued", Type.small.copy(color = Palette.muted, textAlign = TextAlign.End), Modifier.padding(start = 8.dp))
    }
    if (!block.continued) {
        for (note in notes(section) { "stale since " + hourMinute.format(it.atZone(zone)) }) {
            val lines = fit.note(note)
            Row(Modifier.fillMaxWidth().height(ROW * lines), verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.width(NOTE_INDENT))
                Txt(withGlyphs(note), Type.small.copy(color = if (trouble) Palette.amber else Palette.muted), shrink = lines == 1, lines = lines)
            }
        }
    }
}

/**
 * CI's counts under its header (the feed v3's): the owner's runners as a strip of slots, and the
 * jobs as two figures, those queued with how long the oldest has waited and those running. No
 * count is an Alert, so none is ever amber or red; last known ones fade, as the Docket's do.
 */
@Composable
private fun CiCounts(section: Section, now: State<Instant>, feedStale: Boolean) {
    val fade = if (section.error != null || section.staleSince != null || feedStale) STALE_FADE else 1f
    val runners = section.runners
    if (runners != null) {
        Row(Modifier.fillMaxWidth().height(ROW), verticalAlignment = Alignment.CenterVertically) {
            Caption("Runners", Palette.dim.copy(alpha = fade))
            Spacer(Modifier.weight(1f))
            Txt("${runners.busy}/${runners.total} busy", Type.feedValue.copy(color = (if (runners.busy > 0) Palette.cyan else Palette.muted).copy(alpha = fade)))
        }
        Slots(runners, fade)
    }
    val jobs = section.jobs ?: return
    Row(Modifier.fillMaxWidth().height(14.dp), verticalAlignment = Alignment.Bottom) {
        Caption("Queued", Palette.dim.copy(alpha = fade))
        Spacer(Modifier.weight(1f))
        Caption("Running", Palette.dim.copy(alpha = fade))
    }
    Row(Modifier.fillMaxWidth().height(ROW * JOB_ROWS - 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Txt(jobs.queued.toString(), jobCount.copy(color = (if (jobs.queued > 0) Palette.text else Palette.muted).copy(alpha = fade)))
        val since = jobs.queuedSince
        if (since != null) {
            Spacer(Modifier.width(10.dp))
            Column {
                Txt("oldest", Type.small.copy(color = Palette.muted.copy(alpha = fade)))
                Waited(since, now, fade)
            }
        }
        Spacer(Modifier.weight(1f))
        Txt(jobs.running.toString(), jobCount.copy(color = (if (jobs.running > 0) Palette.cyan else Palette.muted).copy(alpha = fade)))
    }
}

/**
 * How long the oldest queued job has waited, ticking with the Host's clock once a minute: with the
 * countdowns, the only part of the feed that reads the clock. It takes the room its own form takes.
 */
@Composable
private fun Waited(since: Instant, now: State<Instant>, fade: Float) {
    val wait = waited(since, now.value)
    LiveText(wait, Type.small.copy(color = Palette.dim.copy(alpha = fade)), template = wait.replace(Regex("[0-9]"), "0"))
}

private val jobCount = Type.hero.copy(fontSize = 26.sp)

/** The most runners the strip draws one by one; more show as one bar in three parts. */
private const val SLOT_PIPS = 20

/**
 * The owner's runners as slots, in order: the busy ones filled in cyan, the idle ones outlined in
 * mint, the ones away (offline or not there) faint. Past [SLOT_PIPS] they are one bar, each part as
 * wide as its share.
 */
@Composable
private fun Slots(runners: Runners, fade: Float) {
    Spacer(
        Modifier.fillMaxWidth().height(ROW).then(auditedMark("ci:slots:" + runners.busy + ":" + runners.idle + ":" + runners.away)).still {
            val tall = 8.dp.toPx()
            val gap = 3.dp.toPx()
            val hair = 1.dp.toPx()
            val corner = CornerRadius(2.dp.toPx())
            val parts = listOf(runners.busy, runners.idle, runners.away)
            onDrawBehind {
                val top = (size.height - tall) / 2
                fun slot(x: Float, width: Float, part: Int) {
                    val at = Offset(x, top)
                    val room = Size(width, tall)
                    when (part) {
                        0 -> drawRoundRect(Palette.cyan.copy(alpha = fade), topLeft = at, size = room, cornerRadius = corner)
                        1 -> {
                            drawRoundRect(Palette.mint.copy(alpha = 0.18f * fade), topLeft = at, size = room, cornerRadius = corner)
                            drawRoundRect(Palette.mint.copy(alpha = 0.75f * fade), topLeft = at + Offset(hair / 2, hair / 2), size = Size(width - hair, tall - hair), cornerRadius = corner, style = Stroke(hair))
                        }
                        else -> drawRoundRect(Palette.faint.copy(alpha = fade), topLeft = at, size = room, cornerRadius = corner)
                    }
                }
                if (runners.total <= SLOT_PIPS) {
                    val width = (size.width - gap * (runners.total - 1)) / runners.total
                    for (i in 0 until runners.total) slot(i * (width + gap), width, if (i < runners.busy) 0 else if (i < runners.busy + runners.idle) 1 else 2)
                } else {
                    val shown = parts.withIndex().filter { it.value > 0 }
                    val room = size.width - gap * (shown.size - 1)
                    var x = 0f
                    for ((part, count) in shown) {
                        val width = room * count / runners.total
                        slot(x, width, part)
                        x += width + gap
                    }
                }
            }
        },
    )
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
private fun FeedLine(row: FeedRow, now: State<Instant>, bar: Glide?, labelWidth: Dp, resets: String?, lit: Tone?, sectionId: String, lines: Lines) {
    // A row an Alert is about glows in its tone behind it.
    val glow = if (lit == null) {
        Modifier
    } else {
        val color = lit.color()
        auditedMark("glow:row:" + sectionId + "/" + row.label + ":" + lit.name.lowercase(Locale.ROOT)).still {
            val corner = CornerRadius(4.dp.toPx())
            val hair = 1.dp.toPx()
            onDrawBehind {
                drawRoundRect(color.copy(alpha = 0.14f), topLeft = Offset(-4.dp.toPx(), 0f), size = Size(size.width + 8.dp.toPx(), size.height), cornerRadius = corner)
                drawRoundRect(color.copy(alpha = 0.4f), topLeft = Offset(-4.dp.toPx() + hair / 2, hair / 2), size = Size(size.width + 8.dp.toPx() - hair, size.height - hair), cornerRadius = corner, style = Stroke(hair))
            }
        }
    }
    if (row is FeedRow.Text && lines.value > 0) {
        // Too long for one line: the label, wrapped, over its value at the end.
        Column(Modifier.fillMaxWidth().height(ROW * lines.total).then(glow), verticalArrangement = Arrangement.SpaceEvenly) {
            Txt(withGlyphs(row.label), Type.feed, Modifier.fillMaxWidth(), lines = lines.label)
            Txt(withGlyphs(countingText(row.text)), Type.feed.copy(color = if (row.tone == Tone.MUTED) Palette.muted else row.tone.color(), textAlign = TextAlign.End), Modifier.fillMaxWidth(), lines = lines.value)
        }
        return
    }
    if (row is FeedRow.Meter && lines.total > 1) {
        // Standing tall: the label, value and reset time over a bar as wide as the panel.
        Column(Modifier.fillMaxWidth().height(ROW * lines.total).then(glow)) {
            Row(Modifier.fillMaxWidth().height(ROW), verticalAlignment = Alignment.CenterVertically) {
                Txt(withGlyphs(row.label), Type.feed, Modifier.weight(1f), shrink = true)
                Txt(withGlyphs(countingText(row.text)), Type.feedValue.copy(color = row.tone.color(), textAlign = TextAlign.End), Modifier.padding(start = VALUE_GAP), shrink = true)
                val until = row.until
                if (until != null) Countdown(until, now, resets) else if (resets != null) ResetRoom(resets)
            }
            val color = row.tone.color()
            if (bar != null) MeterBar(bar, { color }, Modifier.fillMaxWidth().padding(top = 2.dp).height(6.dp), sheen = false)
        }
        return
    }
    Row(Modifier.fillMaxWidth().height(ROW).then(glow), verticalAlignment = Alignment.CenterVertically) {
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
            is FeedRow.Quiet -> Txt(row.text, Type.feed.copy(color = Palette.muted), shrink = true)
            is FeedRow.Text -> {
                // The value keeps its room; a long label (a repository's name) gives way first, shrinking as it must.
                Txt(withGlyphs(row.label), Type.feed, Modifier.weight(1f), shrink = true)
                Txt(withGlyphs(countingText(row.text)), Type.feed.copy(color = if (row.tone == Tone.MUTED) Palette.muted else row.tone.color(), textAlign = TextAlign.End), Modifier.padding(start = VALUE_GAP), shrink = true)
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

/** A reset time's form, every digit a 0: "0h 00m" for any time under ten hours, "00h 00m" up to a hundred. */
private fun resetForm(until: Instant, now: Instant): String = countdown(until, now).replace(Regex("[0-9]"), "0")

/** The room the widest reset time among [section]'s meters takes, in the form it reads now; null when none has one. */
private fun resetRoom(section: Section, now: Instant): String? =
    // The face is monospaced: the longest form is the widest.
    section.rows.mapNotNull { (it as? FeedRow.Meter)?.until?.let { until -> resetForm(until, now) } }.maxByOrNull { it.length }

/**
 * A usage window's reset, ticking with the Host's clock: the only part of the feed that changes each
 * minute. It takes the room of [room], its section's widest form, so the row moves only when that changes.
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

