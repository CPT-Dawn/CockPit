package dev.cptdawn.cockpit.panel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import androidx.compose.ui.unit.dp
import dev.cptdawn.cockpit.Alert
import dev.cptdawn.cockpit.Tone

/** A pill's room besides its text: the glyph's inset on the left, the padding on the right. */
const val PILL_CHROME = 26f + 12f

/** At most this many alerts sweep in within [SWEEP_WINDOW] seconds; the rest fade in plain, so a storm never strobes. */
private const val SWEEPS = 4
private const val SWEEP_WINDOW = 10.0

/** The pills by page, each page its lines, each line indices into the alerts. */
data class AlertPages(val pages: List<List<List<Int>>>)

/**
 * Packs pills of [widths] into lines of [room], [gap] apart, in order, and the lines into pages of
 * at most [lines]. When they need more than one page, each page's last line keeps [marker] (and a
 * gap) free for its page marker, unless [marker] is null (the marker shows elsewhere), and the pages take turns (see [pageAt]): every alert shows on
 * exactly one page, so none is ever only counted. A pill wider than its line takes a line of its own
 * (and is ellipsised).
 */
fun alertPages(widths: List<Float>, room: Float, gap: Float, lines: Int, marker: Float?): AlertPages {
    val plain = pack(widths, room, gap, lines, marker = null, firstPageOnly = marker != null)
    return if (plain.size <= 1 || marker == null) AlertPages(plain.ifEmpty { listOf(emptyList()) }) else AlertPages(pack(widths, room, gap, lines, marker))
}

/** Packs in order; with a [marker], the last line of each page holds that much less. */
private fun pack(widths: List<Float>, room: Float, gap: Float, lines: Int, marker: Float?, firstPageOnly: Boolean = false): List<List<List<Int>>> {
    val pages = mutableListOf<MutableList<MutableList<Int>>>()
    var used = 0f
    for ((i, width) in widths.withIndex()) {
        val page = pages.lastOrNull()
        val line = page?.lastOrNull()
        val lineRoom = if (marker != null && page?.size == lines) room - gap - marker else room
        when {
            line != null && used + gap + width <= lineRoom -> line += i
            page != null && page.size < lines -> page += mutableListOf(i)
            else -> pages += mutableListOf(mutableListOf(i))
        }
        used = if (line != null && pages.last().last() === line) used + gap + width else width
        if (firstPageOnly && pages.size > 1) return pages
    }
    return pages
}

/**
 * Decides which alerts arrive with a sweep: not the ones already there when the strip
 * appeared (the view's own rise brings them), and at most [SWEEPS] in any [SWEEP_WINDOW].
 */
class Arrivals(present: Collection<String>) {
    private val quiet = present.toMutableSet()
    private val sweeps = ArrayDeque<Double>()

    /** The pill for [source] shows at [now] seconds; true when it should sweep in. */
    fun arrive(source: String, now: Double): Boolean {
        if (quiet.remove(source)) return false
        while (sweeps.isNotEmpty() && sweeps.first() <= now - SWEEP_WINDOW) sweeps.removeFirst()
        if (sweeps.size >= SWEEPS) return false
        sweeps.addLast(now)
        return true
    }
}

/** The alerts' pages, which of them shows, and the tone its page marker takes. */
class AlertPaging(val pages: List<List<List<Int>>>, val page: Int, val markerTone: Tone) {
    val shown: List<List<Int>> get() = pages[page]
}

/**
 * Pages the alerts, critical first, into at most [lines] lines of [room] dp, the pages taking turns
 * at each [turn] (see [pageTurn]). With [inlineMarker] each page's last line keeps room for its
 * page marker; without, the caller shows the marker elsewhere.
 */
@Composable
fun rememberAlertPaging(alerts: List<Alert>, room: Float, lines: Int, gap: Float, turn: Long, inlineMarker: Boolean): AlertPaging {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    fun widthOf(text: String) = with(density) { measurer.measure(withGlyphs(text), Type.body, maxLines = 1, softWrap = false).size.width.toDp().value }
    val widths = alerts.map { widthOf(it.text) + PILL_CHROME }
    val marker = widthOf(MARKER_TEMPLATE) + MARKER_CHROME
    val pages = alertPages(widths, room, gap, lines, if (inlineMarker) marker else null).pages
    val page = pageAt(turn, pages.size)
    // The worst tone of the pages not showing, so a critical one waiting is plain.
    val elsewhere = pages.withIndex().filter { it.index != page }.flatMap { it.value.flatten() }
    return AlertPaging(pages, page, if (elsewhere.any { alerts[it].tone == Tone.CRITICAL }) Tone.CRITICAL else Tone.WARN)
}

/**
 * The page [paging] shows of the alerts, as pills in lines of [room] dp, each pill kept by its
 * source so it arrives once and keeps its place, however often its page comes round. With
 * [inlineMarker] a paged strip ends with its page marker.
 */
@Composable
fun AlertStrip(alerts: List<Alert>, paging: AlertPaging, room: Float, lines: Int, gap: Float, inlineMarker: Boolean, alignment: Alignment.Horizontal = Alignment.Start) {
    val motion = LocalMotion.current
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val arrivals = remember { Arrivals(alerts.map { it.source }) }
    val arrived = remember { HashMap<String, Arrival>() }
    arrived.keys.retainAll(alerts.map { it.source }.toSet())
    val page = paging.shown
    val paged = inlineMarker && paging.pages.size > 1
    val marker = with(density) { measurer.measure(MARKER_TEMPLATE, Type.body, maxLines = 1, softWrap = false).size.width.toDp().value } + MARKER_CHROME
    Column(verticalArrangement = Arrangement.spacedBy(gap.dp), horizontalAlignment = alignment) {
        page.forEachIndexed { n, line ->
            val beside = paged && n == page.lastIndex && page.size == lines
            Row(horizontalArrangement = Arrangement.spacedBy(gap.dp), verticalAlignment = Alignment.CenterVertically) {
                line.forEach { i ->
                    val alert = alerts[i]
                    key(alert.source) {
                        val arrival = arrived.getOrPut(alert.source) {
                            val since = motion.secondsQuietly()
                            Arrival(since, arrivals.arrive(alert.source, since))
                        }
                        // On a page's last line a lone pill leaves the marker its room.
                        AlertPill(alert, arrival, maxWidth = if (beside) room - gap - marker else room)
                    }
                }
                if (beside) AlertPageMarker(paging)
            }
        }
        if (paged && page.size < lines) AlertPageMarker(paging)
    }
}

/** The widest page marker's text, and its room besides the text: the gap and the hairline. */
private const val MARKER_TEMPLATE = "00/00"
private const val MARKER_CHROME = 6f + PAGE_BAR

/** Which page of the alerts shows, in the tone of the worst one waiting on another. */
@Composable
fun AlertPageMarker(paging: AlertPaging, modifier: Modifier = Modifier.height(30.dp), style: androidx.compose.ui.text.TextStyle = Type.body) {
    PageMarker(paging.page, paging.pages.size, style, paging.markerTone.color(), modifier)
}

/** When a pill first showed, in Motion seconds, and whether it sweeps in. */
data class Arrival(val since: Double, val sweep: Boolean)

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
