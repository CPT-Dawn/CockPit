package dev.cptdawn.cockpit.panel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import dev.cptdawn.cockpit.Alert
import dev.cptdawn.cockpit.Tone
import dev.cptdawn.cockpit.stage.Pane
import dev.cptdawn.cockpit.stage.staged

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
                            val since = System.nanoTime() / 1e9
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

/** When a pill first showed, in seconds on the stage's clock (System.nanoTime), and whether it sweeps in. */
data class Arrival(val since: Double, val sweep: Boolean)

/**
 * An alert in its tone: a stadium with a breathing border, a dot (or a triangle when critical)
 * and its text. On [arrival] its fill lifts and settles; one that sweeps in also sends a light
 * along its border. Nothing repeats: after that only the border breathes, slower than once in two seconds.
 */
@Composable
fun AlertPill(alert: Alert, arrival: Arrival? = null, maxWidth: Float = Float.POSITIVE_INFINITY, modifier: Modifier = Modifier) {
    val tone = alert.tone.color()
    val critical = alert.tone == Tone.CRITICAL
    val pane = remember(tone, arrival) {
        Pane(
            radius = 15f,
            fill = tone.copy(alpha = 0.12f),
            edge = tone.copy(alpha = 0.9f),
            breath = if (critical) 2.4f else 3.2f,
            halo = if (critical) 16f else 0f,
            since = arrival?.since,
            sweep = arrival?.sweep == true,
        )
    }
    Row(
        modifier
            .height(30.dp)
            .widthIn(max = maxWidth.dp)
            .staged(pane)
            .drawWithCache {
                val glyph = Path().apply {
                    val cx = 14.dp.toPx()
                    val cy = size.height / 2
                    val s = 4.5.dp.toPx()
                    moveTo(cx, cy - s)
                    lineTo(cx + s, cy + s * 0.8f)
                    lineTo(cx - s, cy + s * 0.8f)
                    close()
                }
                onDrawBehind { if (critical) drawPath(glyph, tone) else drawCircle(tone, 3.5.dp.toPx(), Offset(14.dp.toPx(), size.height / 2)) }
            }
            .padding(start = 26.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Txt(withGlyphs(alert.text), Type.body.copy(color = tone), Modifier.weight(1f, fill = false), shrink = true)
    }
}
