package dev.cptdawn.cockpit.panel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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

/** Which pills show on which line, by index into the alerts, and how many are left over. */
data class AlertLines(val lines: List<List<Int>>, val more: Int)

/**
 * Packs pills of [widths] into at most [lines] lines of [room], [gap] apart, in order. When
 * they do not all fit, the last line gives up pills until a "+N more" pill of width [more]
 * fits beside the rest, every one of them if it must, so no alert is ever hidden uncounted.
 * A pill wider than a line takes a line of its own (and is ellipsised).
 */
fun alertLines(widths: List<Float>, room: Float, gap: Float, lines: Int, more: (Int) -> Float): AlertLines {
    val packed = mutableListOf<MutableList<Int>>()
    var used = 0f
    for ((i, width) in widths.withIndex()) {
        val line = packed.lastOrNull()
        if (line != null && used + gap + width <= room) {
            line += i
            used += gap + width
        } else {
            packed += mutableListOf(i)
            used = width
        }
    }
    if (packed.size <= lines) return AlertLines(packed, more = 0)
    val shown = packed.take(lines).map { it.toMutableList() }
    val last = shown.last()
    fun left() = widths.size - shown.sumOf { it.size }
    fun width(line: List<Int>) = line.sumOf { widths[it].toDouble() }.toFloat() + gap * (line.size - 1).coerceAtLeast(0)
    // Whatever does not show is counted: the last line gives up pills, all of them if it must.
    while (last.isNotEmpty() && width(last) + gap + more(left()) > room) last.removeAt(last.lastIndex)
    return AlertLines(shown, more = left())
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

/**
 * The alerts as pills, critical first, in at most [lines] lines of [room] dp, each pill kept
 * by its source so it arrives once and keeps its place; the ones that do not fit are counted.
 */
@Composable
fun AlertStrip(alerts: List<Alert>, room: Float, lines: Int, gap: Float, alignment: Alignment.Horizontal = Alignment.Start) {
    val motion = LocalMotion.current
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val arrivals = remember { Arrivals(alerts.map { it.source }) }
    fun widthOf(text: String) = with(density) { measurer.measure(withGlyphs(text), Type.body, maxLines = 1, softWrap = false).size.width.toDp().value } + PILL_CHROME
    val widths = alerts.map { widthOf(it.text) }
    val packed = alertLines(widths, room, gap, lines) { widthOf(moreText(it)) }
    Column(verticalArrangement = Arrangement.spacedBy(gap.dp), horizontalAlignment = alignment) {
        packed.lines.forEachIndexed { n, line ->
            Row(horizontalArrangement = Arrangement.spacedBy(gap.dp), verticalAlignment = Alignment.CenterVertically) {
                line.forEach { i ->
                    val alert = alerts[i]
                    key(alert.source) {
                        val since = remember { motion.secondsQuietly() }
                        val sweep = remember { arrivals.arrive(alert.source, since) }
                        AlertPill(alert, Arrival(since, sweep), maxWidth = room)
                    }
                }
                if (n == packed.lines.lastIndex && packed.more > 0) {
                    val shown = packed.lines.flatten().toSet()
                    val worst = if (alerts.indices.any { it !in shown && alerts[it].tone == Tone.CRITICAL }) Tone.CRITICAL else Tone.WARN
                    MorePill(packed.more, worst)
                }
            }
        }
    }
}

private fun moreText(count: Int) = "+$count more"

/** The count of the alerts that do not fit, in the tone of the worst of them. */
@Composable
private fun MorePill(count: Int, tone: Tone) {
    Row(Modifier.height(30.dp), verticalAlignment = Alignment.CenterVertically) {
        Txt(moreText(count), Type.body.copy(color = tone.color()))
    }
}

/** When a pill first showed, in Motion seconds, and whether it sweeps in. */
data class Arrival(val since: Double, val sweep: Boolean)
