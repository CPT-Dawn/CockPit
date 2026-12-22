package dev.cptdawn.cockpit.stage

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign

/** Writes the figures: every text that changes on its own, letter by letter from the atlas. */
internal class Figures(private val frame: Frame) {
    /** What a figure shows, what it showed before it changed and when that was. */
    private class Written {
        var text: CharSequence = ""
        var before: CharSequence = ""
        var at = -10.0

        /** Whether it has been read since it came to rest. */
        var settled = false
    }

    private val written = HashMap<Placed, Written>()
    private val clocks = HashMap<Face, Written>()

    /** Forgets every figure but those of the nodes [here]. */
    fun keep(here: Set<Placed>) {
        written.keys.retainAll(here)
    }

    /** Forgets every figure, so each is read anew. A clock keeps what it showed. */
    fun clear() = written.clear()

    fun figure(placed: Placed, node: Figure, at: Rect) {
        val atlas = frame.atlas
        // A clock keeps its roll however its node is made anew each minute.
        val shown = if (node.roll) clocks.getOrPut(node.face) { Written() } else written.getOrPut(placed) { Written() }
        // Twenty times a second is as fast as anyone reads a counting number, and writing one is not free here.
        val moving = node.moving()
        if (moving) shown.settled = false
        val due = if (moving) node.roll || frame.count % 3 == 0 || shown.text.isEmpty() else !shown.settled
        if (due) {
            val text = node.text()
            if (text.toString() != shown.text.toString()) {
                shown.before = if (shown.text.isEmpty()) text else shown.text
                shown.text = text
                shown.at = frame.clock
            }
            // Once it comes to rest it is read once more, so it always ends on the reading itself.
            if (!moving) shown.settled = true
        }
        val text = shown.text
        val split = if (node.unit == null) -1 else text.lastIndexOf(' ')
        val end = if (split < 0) text.length else split
        val unit = node.unit
        val numberWidth = atlas.width(node.face, text, 0, end)
        val width = numberWidth + if (split < 0 || unit == null) 0f else node.gap + atlas.width(unit, text, split + 1, text.length)
        var x = when (node.align) {
            TextAlign.End, TextAlign.Right -> at.right - width
            TextAlign.Center -> at.center.x - width / 2
            else -> at.left
        }
        val base = snapped(at.top + node.baseline, frame.scale)
        for (i in 0 until end) {
            val c = text[i]
            val old = shown.before.getOrNull(i)
            val rolled = if (!node.roll || old == null || old == c) 1f else eased(((frame.clock - shown.at - (end - 1 - i) * .05) / .7).toFloat())
            val cell = atlas.advance(node.face, c)
            // The colon stands back from the digits.
            val alpha = node.color.alpha * if (c == ':') .55f else 1f
            if (rolled < 1f && old != null) {
                val rise = node.face.size * .45f
                letter(node.face, old, x, base - rolled * rise, cell, node.color, alpha * (1f - rolled) * (1f - rolled), node.glow)
                letter(node.face, c, x, base + (1f - rolled) * rise, cell, node.color, alpha * rolled * rolled, node.glow + (1f - rolled))
            } else {
                letter(node.face, c, x, base, cell, node.color, alpha, node.glow)
            }
            x += cell
        }
        if (split < 0 || unit == null) return
        x += node.gap
        for (i in split + 1 until text.length) {
            val cell = atlas.advance(unit, text[i])
            letter(unit, text[i], x, base, cell, node.unitColor, node.unitColor.alpha, node.glow * .5f)
            x += cell
        }
    }

    /** Writes [c] in the middle of a cell that starts at [x] and is [cell] wide, standing on [base]. */
    fun letter(face: Face, c: Char, x: Float, base: Float, cell: Float, color: Color, alpha: Float, glow: Float) {
        if (c == ' ' || alpha <= .004f) return
        val glyph = frame.atlas.glyph(face, c)
        val scale = frame.scale
        frame.letters.add { d, i ->
            d[i] = snapped(x + (cell - glyph.advance) / 2 + glyph.left, scale)
            d[i + 1] = base + glyph.top
            d[i + 2] = glyph.width
            d[i + 3] = glyph.height
            d[i + 4] = glyph.u0
            d[i + 5] = glyph.v0
            d[i + 6] = glyph.u1
            d[i + 7] = glyph.v1
            d[i + 8] = color.red * alpha
            d[i + 9] = color.green * alpha
            d[i + 10] = color.blue * alpha
            d[i + 11] = alpha
            d[i + 12] = glow
        }
    }
}
