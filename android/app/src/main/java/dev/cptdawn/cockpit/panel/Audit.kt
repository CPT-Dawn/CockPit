package dev.cptdawn.cockpit.panel

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow

/**
 * Checks that every text is shown whole: not cut short, and inside its panel and the screen.
 * Only tests provide one; on the tablet [LocalAudit] is null and nothing is recorded.
 */
class LayoutAudit {
    internal class Placed(val text: String, val area: Area?, val screen: Area?) {
        var bounds: Rect? = null
        var cutShort = false
        var color: Color = Color.Unspecified
    }

    /** A text on screen: where it sits once laid out, and the colour it is drawn in (Unspecified where the audit cannot tell). */
    data class Shown(val text: String, val bounds: Rect?, val color: Color)

    /** Where a panel or the screen sits, once laid out; a [round] area is the circle inscribed in its bounds. */
    class Area(val round: Boolean = false) {
        var bounds: Rect? = null
    }

    private val shown = LinkedHashSet<Placed>()
    private val marked = LinkedHashSet<Placed>()

    internal fun add(placed: Placed) = shown.add(placed)

    internal fun remove(placed: Placed) = shown.remove(placed)

    internal fun mark(placed: Placed) = marked.add(placed)

    internal fun unmark(placed: Placed) = marked.remove(placed)

    /** Every mark drawn now: what the view shows without words, such as a glow or an icon (see [auditedMark]). */
    fun marks(): List<String> = marked.map { it.text }

    /** Where the mark [name] sits on screen, once laid out. */
    fun markBounds(name: String): Rect? = marked.firstOrNull { it.text == name }?.bounds

    /** Every text on screen now. */
    fun texts(): List<String> = shown.map { it.text }

    /** Every text on screen now, with where it sits and its colour. */
    fun shown(): List<Shown> = shown.map { Shown(it.text, it.bounds, it.color) }

    /** Every text on screen now that must stay inside a ring (see [Area.round]). */
    fun ringed(): List<String> = shown.filter { it.area?.round == true }.map { it.text }

    /** Where [text] sits on screen, once laid out: the first shown with that text. */
    fun bounds(text: String): Rect? = shown.firstOrNull { it.text == text }?.bounds

    /** Where [text] sits on screen, once laid out: the first shown with that text inside a ring, or with [ringed] false outside one. */
    fun bounds(text: String, ringed: Boolean): Rect? = shown.firstOrNull { it.text == text && (it.area?.round == true) == ringed }?.bounds

    fun problems(): List<String> =
        (shown + marked).mapNotNull { p ->
            val bounds = p.bounds ?: return@mapNotNull "'${p.text}' was never laid out"
            when {
                p.cutShort -> "'${p.text}' is cut short"
                p.area?.round == true && p.area.bounds?.circleHolds(bounds) == false -> "'${p.text}' leaves its ring"
                p.screen?.bounds?.encloses(bounds) == false -> "'${p.text}' leaves the screen"
                p.area?.bounds?.encloses(bounds) == false -> "'${p.text}' leaves its panel"
                else -> null
            }
        }

    /** Whether [r] lies inside the circle inscribed in this square, give or take half a pixel. */
    private fun Rect.circleHolds(r: Rect): Boolean {
        val radius = minOf(width, height) / 2 + 0.5f
        return listOf(r.topLeft, r.topRight, r.bottomLeft, r.bottomRight).all { (it - center).getDistance() <= radius }
    }

    private fun Rect.encloses(r: Rect) = r.left >= left - 0.5f && r.top >= top - 0.5f && r.right <= right + 0.5f && r.bottom <= bottom + 0.5f
}

val LocalAudit = staticCompositionLocalOf<LayoutAudit?> { null }
internal val LocalArea = staticCompositionLocalOf<LayoutAudit.Area?> { null }
internal val LocalScreen = staticCompositionLocalOf<LayoutAudit.Area?> { null }

private fun LayoutCoordinates.rectInRoot(): Rect = Rect(positionInRoot(), Size(size.width.toFloat(), size.height.toFloat()))

/** An area texts must stay inside, when a test audits the layout: its bounds, or with [round] the circle inscribed in them. */
@Composable
internal fun auditArea(round: Boolean = false): Pair<LayoutAudit.Area?, Modifier> {
    if (LocalAudit.current == null) return null to Modifier
    val area = remember(round) { LayoutAudit.Area(round) }
    return area to Modifier.onGloballyPositioned { area.bounds = it.rectInRoot() }
}

/** Records, for a test's audit, a text drawn on a canvas in a box sized to hold it; nothing on the tablet. */
@Composable
internal fun auditedText(text: String, overflows: Boolean = false): Modifier {
    val audit = LocalAudit.current ?: return Modifier
    val area = LocalArea.current
    val screen = LocalScreen.current
    val placed = remember(text) { LayoutAudit.Placed(text, area, screen) }
    placed.cutShort = overflows
    DisposableEffect(placed) {
        audit.add(placed)
        onDispose { audit.remove(placed) }
    }
    return Modifier.onGloballyPositioned { placed.bounds = it.rectInRoot() }
}

/**
 * Records, for a test's audit, a mark drawn without words ([name] says what it shows, such as
 * "battery:warn:charging"); a [contained] one must stay inside its panel and the screen. Nothing on the tablet.
 */
@Composable
internal fun auditedMark(name: String, contained: Boolean = true): Modifier {
    val audit = LocalAudit.current ?: return Modifier
    val area = if (contained) LocalArea.current else null
    val screen = if (contained) LocalScreen.current else null
    val placed = remember(name) { LayoutAudit.Placed(name, area, screen) }
    DisposableEffect(placed) {
        audit.mark(placed)
        onDispose { audit.unmark(placed) }
    }
    return Modifier.onGloballyPositioned { placed.bounds = it.rectInRoot() }
}

/** One line of text in a panel (or up to [lines], wrapped), ellipsised if it must be; a test's audit records whether it fits. */
@Composable
fun Txt(text: String, style: TextStyle, modifier: Modifier = Modifier, shrink: Boolean = false, lines: Int = 1) = Txt(AnnotatedString(text), style, modifier, shrink, lines)

/** As above; with [shrink], a single line too long for its room steps down to 80 % of its size before it is ellipsised. */
@Composable
fun Txt(text: AnnotatedString, style: TextStyle, modifier: Modifier = Modifier, shrink: Boolean = false, lines: Int = 1) {
    val audit = LocalAudit.current
    var audited: Modifier = Modifier
    var onLayout: (TextLayoutResult) -> Unit = {}
    if (audit != null) {
        val area = LocalArea.current
        val screen = LocalScreen.current
        val placed = remember(text.text) { LayoutAudit.Placed(text.text, area, screen) }
        placed.color = style.color
        DisposableEffect(placed) {
            audit.add(placed)
            onDispose { audit.remove(placed) }
        }
        audited = Modifier.onGloballyPositioned { placed.bounds = it.rectInRoot() }
        onLayout = { placed.cutShort = it.hasVisualOverflow }
    }
    val autoSize = if (shrink && lines == 1) TextAutoSize.StepBased(minFontSize = style.fontSize * 0.8f, maxFontSize = style.fontSize, stepSize = 0.25.sp) else null
    val hidden = if (LocalPass.current == Pass.LIVE) Modifier.drawWithContent { } else Modifier
    BasicText(text, modifier.then(audited).then(hidden), style = style, maxLines = lines, softWrap = lines > 1, overflow = TextOverflow.Ellipsis, onTextLayout = onLayout, autoSize = autoSize)
}

/**
 * One line of a name of any length, such as a track's title or an output's: whole when it fits its
 * room, stepping down to 80 % of its size as [Txt] does; longer, it is cut on purpose to the longest
 * start that fits at that size, ending in an ellipsis, so it never runs past its room.
 */
@Composable
fun NameTxt(name: String, style: TextStyle, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(modifier) {
        val room = constraints.maxWidth
        val smallest = style.copy(fontSize = style.fontSize * 0.8f)
        val shown = remember(name, style, room) {
            fitted(name, room) { measurer.measure(withGlyphs(it), smallest, maxLines = 1, softWrap = false).size.width }
        }
        Txt(withGlyphs(shown), style, shrink = true)
    }
}

/** [name] whole when [width] says it fits [room], else its longest start that fits with an ellipsis after it. */
internal fun fitted(name: String, room: Int, width: (String) -> Int): String {
    if (width(name) <= room) return name
    fun cut(length: Int): String {
        // Never between the halves of a surrogate pair.
        val end = if (length > 0 && name[length - 1].isHighSurrogate()) length - 1 else length
        return name.take(end).trimEnd() + "…"
    }
    var fits = 0
    var tooLong = name.length
    while (tooLong - fits > 1) {
        val mid = (fits + tooLong) / 2
        if (width(cut(mid)) <= room) fits = mid else tooLong = mid
    }
    return cut(fits)
}

/** A Nerd Font glyph's ink at [fontSizePx], from its pen position: its advance does not hold it. */
internal fun glyphInk(glyph: String, fontSizePx: Float, fonts: FontFamily.Resolver): android.graphics.Rect {
    val paint = android.graphics.Paint().apply {
        typeface = fonts.resolve(Faces.mono, FontWeight.Normal).value as android.graphics.Typeface
        textSize = fontSizePx
    }
    return android.graphics.Rect().also { paint.getTextBounds(glyph, 0, glyph.length, it) }
}

/**
 * One Nerd Font glyph in a box as wide as its ink rather than its advance: the ink runs past the
 * advance, so a gap set beside it shows as set. Drawn in the still pass.
 */
@Composable
fun Glyph(glyph: String, style: TextStyle, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    val text = withGlyphs(glyph)
    val layout = remember(glyph, style) { measurer.measure(text, style, maxLines = 1, softWrap = false) }
    val fonts = LocalFontFamilyResolver.current
    val density = LocalDensity.current
    val ink = remember(glyph, style, density) { glyphInk(glyph, with(density) { style.fontSize.toPx() }, fonts) }
    Spacer(
        with(density) { modifier.size(ink.width().toDp(), layout.size.height.toDp()) }
            .then(auditedText(glyph))
            .still { onDrawBehind { drawText(layout, topLeft = Offset(-ink.left.toFloat(), 0f)) } },
    )
}

/**
 * Text that changes with the Snapshots (a rate, a temperature), drawn in the live pass so the
 * still layer need not re-render each second. It takes the room [template] needs, so the layout
 * never moves; a test's audit flags a text wider than that room.
 */
@Composable
fun LiveText(text: String, style: TextStyle, template: String, modifier: Modifier = Modifier, end: Boolean = false) =
    LiveText(AnnotatedString(text), style, AnnotatedString(template), modifier, end)

@Composable
fun LiveText(text: AnnotatedString, style: TextStyle, template: AnnotatedString, modifier: Modifier = Modifier, end: Boolean = false) {
    val measurer = rememberTextMeasurer()
    val room = remember(style, template) { measurer.measure(template, style, maxLines = 1, softWrap = false) }
    val layout = remember(text, style) { measurer.measure(text, style, maxLines = 1, softWrap = false) }
    val density = LocalDensity.current
    val width = room.size.width
    Spacer(
        with(density) { modifier.size(width.toDp(), room.size.height.toDp()) }
            .then(auditedText(text.text, overflows = layout.size.width > width + 1))
            .then(if (LocalPass.current == Pass.STILL) Modifier else Modifier.drawWithCache { onDrawBehind { drawText(layout, topLeft = Offset(if (end) size.width - layout.size.width else 0f, 0f)) } }),
    )
}
