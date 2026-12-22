package dev.cptdawn.cockpit.stage

import androidx.compose.ui.graphics.Color
import kotlin.math.min

internal val INK = Color(0xFFE6EEF7)
internal val ICE = Color(0xFFBFD8FF)
internal val SLATE = Color(0xFF9AA9BC)
internal val MINT = Color(0xFF4CF5B5)
internal val CYAN = Color(0xFF5AD7FF)
internal val VIOLET = Color(0xFFA78BFA)
internal val EMBER = Color(0xFFFFC9A0)

/** The colour [t] of the way from [a] to [b], channel by channel. Hundreds are mixed each frame, and Compose's own lerp costs more, as it goes through Oklab. */
internal fun mix(a: Color, b: Color, t: Float): Color = Color(a.red + (b.red - a.red) * t, a.green + (b.green - a.green) * t, a.blue + (b.blue - a.blue) * t)

/** Adds a box to this batch, centred on ([cx], [cy]), [hx] by [hy] from there to its edges. [add] makes it light alone, which darkens nothing under it. */
internal fun Batch.box(
    cx: Float, cy: Float, hx: Float, hy: Float, radius: Float,
    from: Color, fromAlpha: Float, to: Color = from, toAlpha: Float = fromAlpha,
    stroke: Float = 0f, soft: Float = 0f, angle: Float = 0f, add: Float = 0f, glow: Float = 0f,
) {
    if (stroke <= 0f || min(hx, hy) < 24f || radius >= min(hx, hy)) return part(cx, cy, hx, hy, radius, from, fromAlpha, to, toAlpha, stroke, soft, angle, add, glow, -1f, -1f, 1f, 1f)
    // Only the edge of a large pane is lit, so only four strips round it are drawn, not all it holds.
    val across = (radius + stroke + soft) * 2 / (hx + soft + 1f)
    val down = (radius + stroke + soft) * 2 / (hy + soft + 1f)
    part(cx, cy, hx, hy, radius, from, fromAlpha, to, toAlpha, stroke, soft, angle, add, glow, -1f, -1f, 1f, -1f + down)
    part(cx, cy, hx, hy, radius, from, fromAlpha, to, toAlpha, stroke, soft, angle, add, glow, -1f, 1f - down, 1f, 1f)
    part(cx, cy, hx, hy, radius, from, fromAlpha, to, toAlpha, stroke, soft, angle, add, glow, -1f, -1f + down, -1f + across, 1f - down)
    part(cx, cy, hx, hy, radius, from, fromAlpha, to, toAlpha, stroke, soft, angle, add, glow, 1f - across, -1f + down, 1f, 1f - down)
}

/** One [box], or the part of one from ([x0], [y0]) to ([x1], [y1]), each -1 to 1 across it. */
private fun Batch.part(
    cx: Float, cy: Float, hx: Float, hy: Float, radius: Float, from: Color, fromAlpha: Float, to: Color, toAlpha: Float,
    stroke: Float, soft: Float, angle: Float, add: Float, glow: Float, x0: Float, y0: Float, x1: Float, y1: Float,
) = add { d, i ->
    d[i] = cx
    d[i + 1] = cy
    d[i + 2] = hx
    d[i + 3] = hy
    d[i + 4] = min(radius, min(hx, hy))
    d[i + 5] = stroke
    d[i + 6] = soft
    d[i + 7] = angle
    d[i + 8] = from.red * fromAlpha
    d[i + 9] = from.green * fromAlpha
    d[i + 10] = from.blue * fromAlpha
    d[i + 11] = fromAlpha
    d[i + 12] = to.red * toAlpha
    d[i + 13] = to.green * toAlpha
    d[i + 14] = to.blue * toAlpha
    d[i + 15] = toAlpha
    d[i + 16] = add
    d[i + 17] = glow
    d[i + 18] = x0
    d[i + 19] = y0
    d[i + 20] = x1
    d[i + 21] = y1
}

internal fun Batch.dot(x: Float, y: Float, r: Float, color: Color, alpha: Float, glow: Float = 0f) = box(x, y, r, r, r, color, alpha, glow = glow)

/** A soft point of light. */
internal fun Batch.spark(x: Float, y: Float, reach: Float, color: Color, alpha: Float, glow: Float = 0f) = box(x, y, .4f, .4f, .4f, color, alpha, soft = reach, add = 1f, glow = glow)
