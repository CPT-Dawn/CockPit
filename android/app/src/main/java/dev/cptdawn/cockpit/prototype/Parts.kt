package dev.cptdawn.cockpit.prototype

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import java.time.Duration
import java.time.Instant
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

// Nebula Cockpit, as Zenith and Hyprland wear it.
object Nebula {
    val void = Color(0xFF04060C)
    val deep = Color(0xFF0A0F1C)
    val glass = Color(0xB80E1424)
    val glassEdge = Color(0x2E4CF5B5)
    val text = Color(0xFFE6ECF5)
    val dim = Color(0xFFA7B1C6)
    val muted = Color(0xFF6C7691)
    val mint = Color(0xFF4CF5B5)
    val cyan = Color(0xFF5AD7FF)
    val violet = Color(0xFF9B8CFF)
    val warn = Color(0xFFFFB86C)
    val critical = Color(0xFFFF5C7C)
}

fun Tone.color(): Color = when (this) {
    Tone.OK -> Nebula.mint
    Tone.BUSY -> Nebula.cyan
    Tone.WARN -> Nebula.warn
    Tone.CRITICAL -> Nebula.critical
    Tone.MUTED -> Nebula.dim
}

/** A tone for a reading against warning and critical thresholds. */
fun toneFor(value: Double, warn: Double, critical: Double): Tone = when {
    value >= critical -> Tone.CRITICAL
    value >= warn -> Tone.WARN
    else -> Tone.OK
}

/**
 * Checks that every text is shown whole: not cut short, and inside its panel and the screen.
 * Only tests provide one; on the tablet [LocalAudit] is null and nothing is recorded.
 */
class LayoutAudit {
    internal class Placed(val text: String, val area: Area?, val screen: Area?) {
        var bounds: Rect? = null
        var cutShort = false
    }

    /** Where a panel or the screen sits, once laid out. */
    class Area {
        var bounds: Rect? = null
    }

    private val shown = LinkedHashSet<Placed>()

    internal fun add(placed: Placed) = shown.add(placed)

    internal fun remove(placed: Placed) = shown.remove(placed)

    fun problems(): List<String> = shown.mapNotNull { p ->
        val bounds = p.bounds ?: return@mapNotNull "'${p.text}' was never laid out"
        when {
            p.cutShort -> "'${p.text}' is cut short"
            p.screen?.bounds?.encloses(bounds) == false -> "'${p.text}' leaves the screen"
            p.area?.bounds?.encloses(bounds) == false -> "'${p.text}' leaves its panel"
            else -> null
        }
    }

    private fun Rect.encloses(r: Rect) = r.left >= left - 0.5f && r.top >= top - 0.5f && r.right <= right + 0.5f && r.bottom <= bottom + 0.5f
}

val LocalAudit = staticCompositionLocalOf<LayoutAudit?> { null }
private val LocalArea = staticCompositionLocalOf<LayoutAudit.Area?> { null }
private val LocalScreen = staticCompositionLocalOf<LayoutAudit.Area?> { null }

private fun LayoutCoordinates.rectInRoot(): Rect = Rect(positionInRoot(), Size(size.width.toFloat(), size.height.toFloat()))

/** An area texts must stay inside, when a test audits the layout. */
@Composable
private fun auditArea(): Pair<LayoutAudit.Area?, Modifier> {
    if (LocalAudit.current == null) return null to Modifier
    val area = remember { LayoutAudit.Area() }
    return area to Modifier.onGloballyPositioned { area.bounds = it.rectInRoot() }
}

/**
 * The 1280×800 design space: inside, 1 dp is one design pixel, scaled to fill the screen, so
 * the mockup is exactly 1280×800 on the tablet whatever its density.
 */
@Composable
fun DesignFrame(dimmed: Boolean, content: @Composable BoxScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        val scale = min(constraints.maxWidth / 1280f, constraints.maxHeight / 800f)
        CompositionLocalProvider(LocalDensity provides Density(scale, 1f)) {
            val (screen, audited) = auditArea()
            Box(
                Modifier
                    .requiredSize(1280.dp, 800.dp)
                    .then(audited)
                    .background(Brush.radialGradient(listOf(Nebula.deep, Nebula.void), center = Offset(640f, 300f) * scale, radius = 1000f * scale))
                    .scanlines(),
            ) {
                CompositionLocalProvider(LocalScreen provides screen) { content() }
                if (dimmed) Box(Modifier.fillMaxSize().background(Color(0x8C000000)))
            }
        }
    }
}

/** Subtle scanlines and a soft vignette, drawn once per size and cached. */
fun Modifier.scanlines(): Modifier = drawWithCache {
    val lines = Path().apply {
        var y = 0f
        while (y < size.height) {
            moveTo(0f, y)
            lineTo(size.width, y)
            y += 3.dp.toPx()
        }
    }
    val vignette = Brush.radialGradient(
        listOf(Color.Transparent, Color(0x66000000)),
        center = Offset(size.width / 2, size.height / 2),
        radius = max(size.width, size.height) * 0.75f,
    )
    onDrawWithContent {
        drawContent()
        drawPath(lines, Color(0x0AFFFFFF), style = Stroke(1f))
        drawRect(vignette)
    }
}

/** Smoked glass with a hairline edge and an optional small-caps title. */
@Composable
fun Panel(modifier: Modifier = Modifier, title: String? = null, accent: Color = Nebula.mint, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    val (area, audited) = auditArea()
    Column(
        modifier
            .then(audited)
            .background(Brush.verticalGradient(listOf(Color(0xC0121A2E), Color(0xB0080C18))), shape)
            .border(1.dp, Brush.linearGradient(listOf(accent.copy(alpha = 0.32f), Nebula.violet.copy(alpha = 0.10f))), shape)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        CompositionLocalProvider(LocalArea provides area) {
            if (title != null) {
                Caption(title, color = accent.copy(alpha = 0.85f))
                Spacer(Modifier.height(6.dp))
            }
            content()
        }
    }
}

/** The gradient hairline from Zenith: transparent, mint, cyan, violet, transparent. */
@Composable
fun Hairline(modifier: Modifier = Modifier) {
    Box(
        modifier.height(1.dp).background(
            Brush.horizontalGradient(
                0f to Color.Transparent,
                0.18f to Nebula.mint.copy(alpha = 0.7f),
                0.5f to Nebula.cyan.copy(alpha = 0.75f),
                0.82f to Nebula.violet.copy(alpha = 0.7f),
                1f to Color.Transparent,
            ),
        ),
    )
}

private val tabular = "tnum"

@Composable
fun Txt(
    text: String,
    size: TextUnit = 14.sp,
    color: Color = Nebula.text,
    weight: FontWeight = FontWeight.Medium,
    mono: Boolean = false,
    align: TextAlign = TextAlign.Start,
    modifier: Modifier = Modifier,
    spacing: TextUnit = TextUnit.Unspecified,
    maxLines: Int = 1,
) {
    val audit = LocalAudit.current
    var audited: Modifier = Modifier
    var onLayout: (androidx.compose.ui.text.TextLayoutResult) -> Unit = {}
    if (audit != null) {
        val area = LocalArea.current
        val screen = LocalScreen.current
        val placed = remember(text) { LayoutAudit.Placed(text, area, screen) }
        DisposableEffect(placed) {
            audit.add(placed)
            onDispose { audit.remove(placed) }
        }
        audited = Modifier.onGloballyPositioned { placed.bounds = it.rectInRoot() }
        onLayout = { placed.cutShort = it.hasVisualOverflow }
    }
    BasicText(
        text,
        modifier.then(audited),
        style = TextStyle(
            color = color,
            fontSize = size,
            fontWeight = weight,
            fontFamily = if (mono) FontFamily.Monospace else FontFamily.SansSerif,
            fontFeatureSettings = tabular,
            textAlign = align,
            letterSpacing = spacing,
        ),
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = onLayout,
    )
}

@Composable
fun Caption(text: String, color: Color = Nebula.dim, modifier: Modifier = Modifier) =
    Txt(text.uppercase(Locale.ROOT), 11.sp, color, FontWeight.SemiBold, modifier = modifier, spacing = 0.14.em)

/** A value that glides to each new sample instead of jumping. */
@Composable
fun glide(target: Float): Float {
    val value by animateFloatAsState(target, tween(900), label = "glide")
    return value
}

/** Draws a stroke twice, wide and faint then thin, for an instrument-light glow. */
private fun DrawScope.glowArc(color: Color, start: Float, sweep: Float, topLeft: Offset, size: Size, width: Float) {
    drawArc(color.copy(alpha = 0.16f), start, sweep, false, topLeft, size, style = Stroke(width * 3.2f, cap = StrokeCap.Round))
    drawArc(color, start, sweep, false, topLeft, size, style = Stroke(width, cap = StrokeCap.Round))
}

/** A thin vector arc gauge, 240° of sweep, with ticks every tenth and the value in the middle. */
@Composable
fun ArcGauge(fraction: Double, value: String, label: String, tone: Tone, diameter: Dp, modifier: Modifier = Modifier, sub: String? = null) {
    val shown = glide(fraction.toFloat().coerceIn(0f, 1f))
    Box(modifier.size(diameter), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 3.dp.toPx()
            val inset = stroke * 3
            val arcSize = Size(size.width - inset * 2, size.height - inset * 2)
            val topLeft = Offset(inset, inset)
            drawArc(Nebula.muted.copy(alpha = 0.35f), 150f, 240f, false, topLeft, arcSize, style = Stroke(stroke * 0.6f))
            val r = arcSize.width / 2
            val c = Offset(size.width / 2, size.height / 2)
            for (i in 0..10) {
                val a = Math.toRadians(150.0 + 24.0 * i)
                val outer = Offset(c.x + (r - stroke * 1.5f) * Math.cos(a).toFloat(), c.y + (r - stroke * 1.5f) * Math.sin(a).toFloat())
                val inner = Offset(c.x + (r - stroke * 3f) * Math.cos(a).toFloat(), c.y + (r - stroke * 3f) * Math.sin(a).toFloat())
                drawLine(Nebula.muted.copy(alpha = 0.6f), inner, outer, 1f)
            }
            glowArc(tone.color(), 150f, 240f * shown, topLeft, arcSize, stroke)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Txt(value, (diameter.value * 0.2f).sp, Nebula.text, FontWeight.SemiBold)
            Caption(label)
            if (sub != null) Txt(sub, 11.sp, Nebula.dim)
        }
    }
}

/** A thin horizontal bar with a glowing fill. */
@Composable
fun Bar(fraction: Double, tone: Tone, modifier: Modifier = Modifier, height: Dp = 4.dp) {
    val shown = glide(fraction.toFloat().coerceIn(0f, 1f))
    Canvas(modifier.height(height + 4.dp)) {
        val h = height.toPx()
        val y = size.height / 2
        drawLine(Nebula.muted.copy(alpha = 0.3f), Offset(0f, y), Offset(size.width, y), h * 0.5f, StrokeCap.Round)
        if (shown > 0f) {
            drawLine(tone.color().copy(alpha = 0.18f), Offset(0f, y), Offset(size.width * shown, y), h * 2.6f, StrokeCap.Round)
            drawLine(tone.color(), Offset(0f, y), Offset(size.width * shown, y), h, StrokeCap.Round)
        }
    }
}

/** A sparkline of the last ten minutes, its area softly filled. */
@Composable
fun Sparkline(history: History, color: Color, modifier: Modifier = Modifier, floor: Double = 0.0, ceiling: Double? = null) {
    Canvas(modifier) {
        if (history.size < 2) return@Canvas
        val step = max(1, history.size / 150)
        val points = history.filterIndexed { i, _ -> i % step == 0 || i == history.lastIndex }
        val top = ceiling ?: (points.max() * 1.15).coerceAtLeast(floor + 1)
        fun y(v: Double) = (size.height * (1 - (v - floor) / (top - floor))).toFloat().coerceIn(0f, size.height)
        val line = Path()
        points.forEachIndexed { i, v ->
            val x = size.width * i / (points.size - 1)
            if (i == 0) line.moveTo(x, y(v)) else line.lineTo(x, y(v))
        }
        val area = Path().apply {
            addPath(line)
            lineTo(size.width, size.height)
            lineTo(0f, size.height)
            close()
        }
        drawPath(area, Brush.verticalGradient(listOf(color.copy(alpha = 0.22f), Color.Transparent)))
        drawPath(line, color.copy(alpha = 0.18f), style = Stroke(4.dp.toPx()))
        drawPath(line, color, style = Stroke(1.4.dp.toPx()))
    }
}

/** One thin vertical bar per core. */
@Composable
fun CoreBars(cores: List<Double>, modifier: Modifier = Modifier) {
    val shown = cores.map { glide((it / 100).toFloat()) }
    Canvas(modifier) {
        val gap = 4.dp.toPx()
        val w = (size.width - gap * (shown.size - 1)) / shown.size
        shown.forEachIndexed { i, f ->
            val x = i * (w + gap)
            drawRect(Nebula.muted.copy(alpha = 0.22f), Offset(x, 0f), Size(w, size.height))
            val color = toneFor(f * 100.0, 85.0, 97.0).let { if (it == Tone.OK) Nebula.mint else it.color() }
            drawRect(color.copy(alpha = 0.85f), Offset(x, size.height * (1 - f)), Size(w, size.height * f))
        }
    }
}

@Composable
fun GlanceChip(chip: Chip, modifier: Modifier = Modifier, big: Boolean = false) {
    val shape = RoundedCornerShape(50)
    val color = chip.tone.color()
    Row(
        modifier
            .background(color.copy(alpha = if (chip.tone == Tone.CRITICAL) 0.16f else 0.07f), shape)
            .border(1.dp, color.copy(alpha = if (chip.tone == Tone.CRITICAL) 0.8f else 0.35f), shape)
            .padding(horizontal = if (big) 14.dp else 10.dp, vertical = if (big) 7.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Canvas(Modifier.size(7.dp)) {
            drawCircle(color.copy(alpha = 0.3f), radius = size.width)
            drawCircle(color)
        }
        Txt(chip.label, if (big) 15.sp else 12.sp, Nebula.dim)
        Txt(chip.text, if (big) 17.sp else 13.sp, color, FontWeight.SemiBold)
    }
}

@Composable
fun AlertPill(alert: Alert, modifier: Modifier = Modifier, big: Boolean = false) {
    val shape = RoundedCornerShape(6.dp)
    val color = alert.tone.color()
    Row(
        modifier
            .background(color.copy(alpha = 0.13f), shape)
            .border(1.dp, color.copy(alpha = 0.75f), shape)
            .padding(horizontal = 10.dp, vertical = if (big) 8.dp else 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Txt(if (alert.tone == Tone.CRITICAL) "▲" else "●", if (big) 14.sp else 11.sp, color)
        Txt(alert.text, if (big) 17.sp else 13.sp, color, FontWeight.SemiBold)
    }
}

/** One bar-feed row: a usage meter with its live reset countdown, or a line of text. */
@Composable
fun FeedRow(row: Row, now: Instant, modifier: Modifier = Modifier, mono: Boolean = false) {
    when (row) {
        is Row.Meter -> Row(modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt(row.label, 12.sp, Nebula.dim, mono = mono, modifier = Modifier.width(52.dp))
            Bar(row.value, row.tone, Modifier.weight(1f), 3.dp)
            Txt(row.text, 12.sp, row.tone.color(), FontWeight.SemiBold, mono = mono, align = TextAlign.End, modifier = Modifier.width(if (row.until == null) 140.dp else 38.dp))
            if (row.until != null) Txt(countdown(now, row.until), 11.sp, Nebula.muted, mono = true, align = TextAlign.End, modifier = Modifier.width(62.dp))
        }
        // The label keeps its width and the value wraps, so no reading is cut short in a narrow column.
        is Row.Text -> Row(modifier.fillMaxWidth().padding(vertical = 1.5.dp), verticalAlignment = Alignment.Top) {
            Txt(row.label, 12.sp, Nebula.dim, mono = mono, modifier = Modifier.padding(end = 10.dp))
            Txt(
                row.text, 12.sp, if (row.tone == Tone.MUTED) Nebula.muted else row.tone.color(),
                mono = mono, align = TextAlign.End, modifier = Modifier.weight(1f), maxLines = 2,
            )
        }
    }
}

@Composable
fun FeedSection(section: Section, now: Instant, modifier: Modifier = Modifier, mono: Boolean = false) {
    Column(modifier) {
        Caption(section.title, Nebula.mint.copy(alpha = 0.85f))
        Spacer(Modifier.height(3.dp))
        section.rows.forEach { FeedRow(it, now, mono = mono) }
    }
}

@Composable
fun TrackLine(track: Track, modifier: Modifier = Modifier, wide: Boolean = true) {
    Column(modifier) {
        Txt(track.title, if (wide) 20.sp else 16.sp, Nebula.text, FontWeight.SemiBold)
        Txt(track.artist + " · " + track.album, 13.sp, Nebula.dim)
        Spacer(Modifier.height(6.dp))
        val f = glide((track.position.seconds.toFloat() / track.length.seconds))
        Canvas(Modifier.fillMaxWidth().height(4.dp)) {
            val y = size.height / 2
            drawLine(Nebula.muted.copy(alpha = 0.3f), Offset(0f, y), Offset(size.width, y), 2f)
            drawLine(
                Brush.horizontalGradient(listOf(Nebula.mint, Nebula.cyan, Nebula.violet), endX = size.width),
                Offset(0f, y), Offset(size.width * f, y), size.height, StrokeCap.Round,
            )
        }
        Row(Modifier.fillMaxWidth()) {
            Txt((if (track.playing) "▶ " else "❚❚ ") + clockOf(track.position), 11.sp, Nebula.muted, mono = true, modifier = Modifier.weight(1f))
            Txt(clockOf(track.length), 11.sp, Nebula.muted, mono = true)
        }
    }
}

// Formats.

const val GIB = 1_073_741_824.0

fun gib(bytes: Long): String = "%.1f GiB".format(Locale.ROOT, bytes / GIB)

fun rate(bytesPerSecond: Double): String = when {
    bytesPerSecond >= 1_000_000 -> "%.1f MB/s".format(Locale.ROOT, bytesPerSecond / 1_000_000)
    else -> "%.0f kB/s".format(Locale.ROOT, bytesPerSecond / 1_000)
}

fun percent(value: Double): String = "%.0f%%".format(Locale.ROOT, value)

fun celsius(value: Double): String = "%.0f °C".format(Locale.ROOT, value)

// Plain arithmetic: Duration's toHoursPart and friends are Java 9, newer than the tablet's Android 8.1.
fun uptime(d: Duration): String {
    val s = d.seconds
    return "%dd %dh %02dm".format(Locale.ROOT, s / 86_400, s / 3_600 % 24, s / 60 % 60)
}

fun clockOf(d: Duration): String = "%d:%02d".format(Locale.ROOT, d.seconds / 60, d.seconds % 60)

/** Time left until a usage window resets: days and hours, hours and minutes, or minutes and seconds. */
fun countdown(now: Instant, until: Instant): String {
    val s = Duration.between(now, until).seconds.coerceAtLeast(0)
    return when {
        s >= 86_400 -> "%dd %02dh".format(Locale.ROOT, s / 86_400, s / 3_600 % 24)
        s >= 3_600 -> "%dh %02dm".format(Locale.ROOT, s / 3_600, s / 60 % 60)
        else -> "%dm %02ds".format(Locale.ROOT, s / 60, s % 60)
    }
}
