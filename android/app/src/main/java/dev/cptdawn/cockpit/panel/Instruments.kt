package dev.cptdawn.cockpit.panel

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.DrawResult
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import dev.cptdawn.cockpit.Glide
import dev.cptdawn.cockpit.History
import dev.cptdawn.cockpit.Tone
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

// The instruments. Each draws in its own layer and reads its moving values only while drawing,
// so a frame re-records that layer alone and nothing recomposes between Snapshots.

/** A load's colour: mint at rest, cyan when busy, amber high, crit near full. One ramp, sampled, so no colour is built per frame. */
private val LOAD_RAMP: Array<Color> = Array(65) { i ->
    val f = i / 64f
    when {
        f < 0.55f -> lerp(Palette.mint, Palette.cyan, f / 0.55f)
        f < 0.85f -> lerp(Palette.cyan, Palette.amber, (f - 0.55f) / 0.3f)
        else -> lerp(Palette.amber, Palette.crit, ((f - 0.85f) / 0.12f).coerceAtMost(1f))
    }
}

fun loadColor(fraction: Float): Color = LOAD_RAMP[(fraction.coerceIn(0f, 1f) * 64).toInt()]

/**
 * A temperature's tone against warning and critical thresholds, with 2 degrees of hysteresis so
 * a reading on the edge does not flicker: it leaves a tone only 2 degrees back below it.
 */
class Heat(private val warn: Float, private val critical: Float) {
    private var tone = Tone.OK

    fun tone(celsius: Float?): Tone {
        if (celsius == null) return Tone.MUTED.also { tone = Tone.OK }
        tone = when {
            celsius >= critical -> Tone.CRITICAL
            celsius >= warn -> if (tone == Tone.CRITICAL && celsius > critical - 2) Tone.CRITICAL else Tone.WARN
            tone == Tone.WARN || tone == Tone.CRITICAL -> if (celsius > warn - 2) Tone.WARN else Tone.OK
            else -> Tone.OK
        }
        return tone
    }
}

/** A fast-out-slow-in ease for one-shot moments. */
/** How long a roll can run, stagger included. */
private const val ROLL_SECONDS = 0.6

private fun ease(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    return 1f - (1f - x) * (1f - x) * (1f - x)
}

/** Draws a stroke as light: a wider faint pass under the core line, no blur. */
private fun DrawScope.glowLine(color: Color, start: Offset, end: Offset, width: Float, glow: Float = 1f) {
    drawLine(color.copy(alpha = color.alpha * 0.16f * glow), start, end, width * 2.6f, StrokeCap.Round)
    drawLine(color, start, end, width, StrokeCap.Round)
}

/**
 * Draws arcs as polylines of short straight strokes. HWUI on Android 8.1 rasterises a drawArc
 * whose sweep changed on the CPU, every frame it moves; lines it tessellates on the GPU for free.
 */
class ArcPen {
    private val points = FloatArray(4 * 120)
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE
        strokeCap = android.graphics.Paint.Cap.BUTT
    }

    /** An arc from [start] degrees through [sweep], with round ends when [caps]. */
    fun arc(scope: DrawScope, color: Color, start: Float, sweep: Float, center: Offset, radius: Float, width: Float, caps: Boolean = true) {
        if (sweep <= 0.05f) return
        val steps = (sweep / 3f).toInt().coerceIn(1, 119)
        var n = 0
        var px = 0f
        var py = 0f
        for (k in 0..steps) {
            val a = (start + sweep * k / steps) * (PI / 180).toFloat()
            val x = center.x + radius * cos(a)
            val y = center.y + radius * sin(a)
            if (k > 0) {
                points[n++] = px
                points[n++] = py
                points[n++] = x
                points[n++] = y
            }
            px = x
            py = y
        }
        paint.color = color.argb()
        paint.strokeWidth = width
        scope.drawContext.canvas.nativeCanvas.drawLines(points, 0, n, paint)
        if (caps) {
            scope.drawCircle(color, width / 2, polar(center, radius, start))
            scope.drawCircle(color, width / 2, polar(center, radius, start + sweep))
        }
    }

    /** The arc as light: a wide faint pass, then the core. */
    fun glow(scope: DrawScope, color: Color, start: Float, sweep: Float, center: Offset, radius: Float, width: Float, glow: Float = 1f) {
        arc(scope, color.copy(alpha = color.alpha * 0.14f * glow), start, sweep, center, radius, width * 3f, caps = false)
        arc(scope, color, start, sweep, center, radius, width)
    }
}

private fun polar(center: Offset, radius: Float, degrees: Float): Offset {
    val a = degrees * (PI / 180).toFloat()
    return Offset(center.x + radius * cos(a), center.y + radius * sin(a))
}

/** A live layer turning about its centre once every [period] seconds; the turn re-records nothing. */
@Composable
fun Modifier.turning(motion: Motion, period: Double, block: CacheDrawScope.() -> DrawResult): Modifier =
    if (LocalPass.current == Pass.STILL) this else graphicsLayer { rotationZ = motion.cycle(period) * 360f }.drawWithCache(block)

/**
 * Lines grouped by colour and drawn with one native drawLines call per group: the renderer pays
 * per call, not per line, so 24 spokes cost a handful of calls.
 */
private class LineBatch(groups: Int, capacity: Int) {
    private val points = Array(groups) { FloatArray(capacity * 4) }
    private val counts = IntArray(groups)
    private val colors = arrayOfNulls<Color>(groups)
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE
        strokeCap = android.graphics.Paint.Cap.ROUND
    }

    fun clear() = counts.fill(0)

    fun add(group: Int, color: Color, from: Offset, to: Offset) {
        val p = points[group]
        var n = counts[group]
        if (n + 4 > p.size) return
        p[n++] = from.x
        p[n++] = from.y
        p[n++] = to.x
        p[n++] = to.y
        counts[group] = n
        colors[group] = color
    }

    fun draw(scope: DrawScope, width: Float) {
        paint.strokeWidth = width
        for (g in counts.indices) {
            if (counts[g] == 0) continue
            paint.color = colors[g]!!.argb()
            scope.drawContext.canvas.nativeCanvas.drawLines(points[g], 0, counts[g], paint)
        }
    }
}

private fun Color.argb(): Int = android.graphics.Color.argb((alpha * 255).toInt(), (red * 255).toInt(), (green * 255).toInt(), (blue * 255).toInt())

/** The reactor's rings, read once: the geometry its three layers share. */
private class Rings(size: Size, dp: Float) {
    val c = Offset(size.width / 2, size.height / 2)
    val outer = min(size.width, size.height) / 2 - 4 * dp
    val tickIn = outer - 6 * dp
    val loadR = outer - 14 * dp
    val r1 = outer - 26 * dp
    val r0 = outer * 0.42f
    val heatR = r0 - 10 * dp
}

/**
 * The CPU reactor: one spoke per core the Snapshot reports, rippling as a load spike runs round
 * the ring; an outer arc for the total load that breathes; a temperature arc on the inside; a
 * radar sweep turning once a minute that lights the spokes it passes; a flash on a core that jumps.
 * Ticks, rings and spoke tracks are kept as a texture; the sweep is a kept layer that only turns.
 */
@Composable
fun Reactor(cores: () -> List<Glide>, count: Int, load: Glide, temperature: Glide, heat: () -> Tone, modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    val flashes = remember { FlashBook() }
    val pen = remember { ArcPen() }
    val cores16 = remember { LineBatch(SPOKE_SHADES, 64) }
    val glows = remember { LineBatch(SPOKE_SHADES, 64) }
    Box(modifier) {
        Spacer(
            Modifier.fillMaxSize().still {
                val g = Rings(size, 1.dp.toPx())
                val hair = Stroke(1.dp.toPx())
                val n = count.coerceAtLeast(1)
                val step = 360f / n
                val width = min(8.dp.toPx(), 0.55f * (2 * PI.toFloat() * g.r0 / n))
                onDrawBehind {
                    for (i in 0 until 72) {
                        val deg = i * 5f - 90f
                        val major = i % 6 == 0
                        drawLine(Palette.outline.copy(alpha = if (major) 0.34f else 0.14f), polar(g.c, if (major) g.tickIn - 3.dp.toPx() else g.tickIn, deg), polar(g.c, g.outer, deg), 1.dp.toPx())
                    }
                    drawCircle(Palette.outline.copy(alpha = 0.08f), g.loadR, g.c, style = hair)
                    drawCircle(Palette.outline.copy(alpha = 0.10f), g.heatR, g.c, style = hair)
                    drawCircle(Palette.outline.copy(alpha = 0.06f), g.r0 - 22.dp.toPx(), g.c, style = hair)
                    for (i in 0 until count) {
                        val deg = -90f + step * i + step / 2
                        drawLine(Palette.outline.copy(alpha = 0.07f), polar(g.c, g.r0, deg), polar(g.c, g.r1, deg), width, StrokeCap.Round)
                    }
                    drawArc(Palette.outline.copy(alpha = 0.10f), 135f, 270f, false, Offset(g.c.x - g.heatR, g.c.y - g.heatR), Size(g.heatR * 2, g.heatR * 2), style = Stroke(3.dp.toPx(), cap = StrokeCap.Round))
                }
            },
        )
        // The radar sweep, a minute a lap: slow enough to read as calm.
        Spacer(
            Modifier.fillMaxSize().turning(motion, SCAN_SECONDS) {
                val g = Rings(size, 1.dp.toPx())
                val brush = Brush.sweepGradient(0f to Color.Transparent, 0.62f to Color.Transparent, 1f to Palette.mint.copy(alpha = 0.085f), center = g.c)
                onDrawBehind { rotate(-90f, g.c) { drawCircle(brush, g.r1 + 2.dp.toPx(), g.c) } }
            },
        )
        Spacer(
            Modifier.fillMaxSize().live {
                val g = Rings(size, 1.dp.toPx())
                onDrawBehind {
                    val now = motion.seconds()
                    val list = cores()
                    val n = list.size.coerceAtLeast(1)
                    val scan = motion.cycle(SCAN_SECONDS) * 360f - 90f
                    val step = 360f / n
                    val width = min(8.dp.toPx(), 0.55f * (2 * PI.toFloat() * g.r0 / n))
                    cores16.clear()
                    glows.clear()
                    for (i in list.indices) {
                        val deg = -90f + step * i + step / 2
                        val f = list[i].value.coerceIn(0f, 1f)
                        val start = polar(g.c, g.r0, deg)
                        val tip = polar(g.c, g.r0 + (g.r1 - g.r0) * max(f, 0.035f), deg)
                        val behind = ((scan - deg) % 360f + 360f) % 360f
                        val lit = behind < 40f
                        val shade = (f * (SPOKE_SHADES - 1)).toInt()
                        val color = loadColor(shade / (SPOKE_SHADES - 1f))
                        cores16.add(shade, if (lit) lerp(color, Palette.text, 0.25f) else color.copy(alpha = 0.82f), start, tip)
                        // Light only where it means something: under the sweep, or a core running hot.
                        if (lit || f > 0.5f) glows.add(shade, color.copy(alpha = if (lit) 0.2f else 0.12f), start, tip)
                        val flash = flashes.strength(i, list[i].target, now)
                        if (flash > 0f) drawCircle(lerp(color, Palette.text, 0.6f).copy(alpha = 0.5f * flash), width * 0.8f, tip)
                    }
                    glows.draw(this, width * 2.6f)
                    cores16.draw(this, width)
                    // Total load: a breathing arc from twelve o'clock.
                    val loadF = load.value.coerceIn(0f, 1f)
                    if (loadF > 0.002f) {
                        val breath = 0.72f + 0.28f * motion.breathe(6.0)
                        pen.glow(this, loadColor(loadF).copy(alpha = breath), -90f, 360f * loadF, g.c, g.loadR, 3.dp.toPx(), glow = breath)
                        drawCircle(Palette.text.copy(alpha = 0.85f), 2.2.dp.toPx(), polar(g.c, g.loadR, -90f + 360f * loadF))
                    }
                    // Temperature: 30 to 100 degrees over 270 degrees of arc, in its tone.
                    val t = ((temperature.value - 30f) / 70f).coerceIn(0f, 1f)
                    val tone = heat()
                    if (t > 0f) {
                        val pulse = if (tone == Tone.WARN || tone == Tone.CRITICAL) 0.7f + 0.3f * motion.breathe(2.4) else 1f
                        pen.glow(this, (if (tone == Tone.OK) Palette.cyan else tone.color()).copy(alpha = pulse), 135f, 270f * t, g.c, g.heatR, 3.dp.toPx(), glow = 0.7f)
                    }
                }
            },
        )
    }
}

private const val SCAN_SECONDS = 60.0

/** How many colours of the load ramp the spokes are drawn in. */
private const val SPOKE_SHADES = 12

/** Remembers each core's last target, and when it last jumped by more than a quarter, at most once in 2 s. */
private class FlashBook {
    private var last = FloatArray(0)
    private var at = DoubleArray(0)

    fun strength(i: Int, target: Float, now: Double): Float {
        if (i >= last.size) {
            last = last.copyOf(i + 1)
            at = at.copyOf(i + 1).also { it.fill(-10.0, at.size) }
            last[i] = target
        }
        if (target - last[i] > 0.25f && now - at[i] > 2.0) at[i] = now
        last[i] = target
        val age = (now - at[i]).toFloat()
        return if (age < 0.35f) 1f - age / 0.35f else 0f
    }
}

/**
 * The GPU's 270 degree arc: a value arc with a needle dot trailing a short comet, a faint dashed
 * ring turning slowly, and a ring pulse when the load crosses a quarter upward.
 */
@Composable
fun ArcGauge(value: Glide, color: Color, modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    val trail = remember { Trail() }
    val pen = remember { ArcPen() }
    Box(modifier) {
        Spacer(
            Modifier.fillMaxSize().still {
                val c = Offset(size.width / 2, size.height / 2)
                val r = min(size.width, size.height) / 2 - 12.dp.toPx()
                onDrawBehind {
                    drawArc(Palette.outline.copy(alpha = 0.08f), 135f, 270f, false, Offset(c.x - r, c.y - r), Size(r * 2, r * 2), style = Stroke(7.dp.toPx(), cap = StrokeCap.Round))
                    for (i in 0..10) {
                        val deg = 135f + 27f * i
                        val major = i % 5 == 0
                        drawLine(Palette.outline.copy(alpha = if (major) 0.4f else 0.18f), polar(c, r + 7.dp.toPx(), deg), polar(c, r + (if (major) 13 else 10).dp.toPx(), deg), 1.dp.toPx())
                    }
                }
            },
        )
        // A dashed outer ring turning at 3 degrees a second.
        Spacer(
            Modifier.fillMaxSize().turning(motion, 120.0) {
                val c = Offset(size.width / 2, size.height / 2)
                val r = min(size.width, size.height) / 2 + 5.dp.toPx()
                val dashes = FloatArray(48 * 4).also { p ->
                    for (i in 0 until 48) {
                        val a = polar(c, r, i * 7.5f)
                        val b = polar(c, r, i * 7.5f + 3f)
                        p[i * 4] = a.x
                        p[i * 4 + 1] = a.y
                        p[i * 4 + 2] = b.x
                        p[i * 4 + 3] = b.y
                    }
                }
                val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    this.color = color.copy(alpha = 0.12f).argb()
                    strokeWidth = 1.dp.toPx()
                }
                onDrawBehind { drawContext.canvas.nativeCanvas.drawLines(dashes, paint) }
            },
        )
        Spacer(
            Modifier.fillMaxSize().live {
                val c = Offset(size.width / 2, size.height / 2)
                val r = min(size.width, size.height) / 2 - 12.dp.toPx()
                val width = 7.dp.toPx()
                onDrawBehind {
                    val now = motion.seconds()
                    val f = value.value.coerceIn(0f, 1f)
                    if (f > 0.002f) pen.glow(this, color, 135f, 270f * f, c, r, width, glow = 0.9f + min(0.6f, abs(value.velocity) * 2f))
                    val tipDeg = 135f + 270f * f
                    trail.push(tipDeg)
                    for (k in 3 downTo 1) drawCircle(Palette.text.copy(alpha = 0.10f * (4 - k)), 3.dp.toPx(), polar(c, r, trail.at(k)))
                    drawCircle(Palette.text.copy(alpha = 0.9f), 3.2.dp.toPx(), polar(c, r, tipDeg))
                    val pulse = trail.crossed(f, now)
                    if (pulse > 0f) drawCircle(color.copy(alpha = 0.35f * (1f - pulse)), 4.dp.toPx() + 10.dp.toPx() * pulse, polar(c, r, tipDeg), style = Stroke(1.5.dp.toPx()))
                }
            },
        )
    }
}

/** The needle's last few angles, and when its value last crossed a quarter going up. */
private class Trail {
    private val angles = FloatArray(4)
    private var head = 0
    private var lastQuarter = -1
    private var pulseAt = -10.0

    fun push(angle: Float) {
        head = (head + 1) % angles.size
        angles[head] = angle
    }

    /** The angle [k] frames ago. */
    fun at(k: Int): Float = angles[(head - k).mod(angles.size)]

    /** 0 to 1 through a 250 ms pulse after the value crossed a quarter upward, else 0. */
    fun crossed(f: Float, now: Double): Float {
        val quarter = floor(f * 4).toInt()
        if (lastQuarter >= 0 && quarter > lastQuarter) pulseAt = now
        lastQuarter = quarter
        val age = (now - pulseAt).toFloat()
        return if (age < 0.25f) age / 0.25f else 0f
    }
}

/**
 * The one bar every instrument and feed row shares: a track, a toned fill, a bright head whose
 * glow grows with how fast the bar moves, and a sheen that runs the fill every 12 s.
 */
@Composable
fun MeterBar(glide: Glide, color: () -> Color, modifier: Modifier = Modifier, sheenPhase: Float = 0f, sheen: Boolean = true) {
    val motion = LocalMotion.current
    Spacer(
        modifier.live {
            val h = size.height
            val radius = CornerRadius(h / 2, h / 2)
            val sheenWidth = 40.dp.toPx()
            val gleam = Brush.horizontalGradient(listOf(Color.Transparent, Color.White.copy(alpha = 0.16f), Color.Transparent), startX = 0f, endX = sheenWidth)
            onDrawBehind {
                // A still bar without a sheen redraws only when a Snapshot moves it.
                motion.beat()
                if (sheen || glide.moving) motion.frame()
                drawRoundRect(Palette.outline.copy(alpha = 0.10f), cornerRadius = radius)
                val f = glide.value.coerceIn(0f, 1f)
                val w = size.width * f
                if (w < 0.5f) return@onDrawBehind
                val tone = color()
                drawRoundRect(Brush.horizontalGradient(listOf(tone.copy(alpha = 0.55f), tone), startX = 0f, endX = max(w, 1f)), size = Size(max(w, h), h), cornerRadius = radius)
                val speed = min(1f, abs(glide.velocity) * 2.5f)
                drawCircle(tone.copy(alpha = 0.10f + 0.2f * speed), h * 1.2f, Offset(w - 1.dp.toPx(), h / 2))
                drawLine(Palette.text.copy(alpha = 0.5f + 0.45f * speed), Offset(w - 1.dp.toPx(), 0f), Offset(w - 1.dp.toPx(), h), 1.5.dp.toPx())
                val run = motion.cycle(12.0) * 12f / 1.6f + sheenPhase
                if (sheen && run in 0f..1f) clipRect(0f, 0f, w, h) { translate(-sheenWidth + run * (w + sheenWidth), 0f) { drawRect(gleam, size = Size(sheenWidth, h)) } }
            }
        },
    )
}

/** One line on a [Graph]: a reading's history, the glide its live head rides, its colour. */
class Series(val history: History, val head: Glide, val color: Color)

/**
 * A history graph: each series scrolls left at constant speed as the Host's time runs, its newest
 * point gliding in at the right edge where a live dot pulses. [scale] is the value at the top.
 * Lines and fills are batches of straight strokes, which the renderer tessellates on the GPU; a
 * Path would be rasterised on the CPU and uploaded each time it changed. They are rebuilt only for
 * a new Snapshot or a moving scale; between them a frame only shifts them.
 */
@Composable
fun Graph(series: List<Series>, scale: () -> Float, modifier: Modifier = Modifier, windowSeconds: Float = 600f, fill: Boolean = true, grid: Boolean = true, dot: Boolean = true) {
    val motion = LocalMotion.current
    val current by rememberUpdatedState(series)
    Box(modifier) {
        if (grid) {
            Spacer(
                Modifier.fillMaxSize().still {
                    onDrawBehind {
                        val w = size.width
                        val h = size.height
                        for (k in 1..3) drawLine(Palette.outline.copy(alpha = 0.05f), Offset(0f, h * k / 4), Offset(w, h * k / 4), 1f)
                        drawLine(Palette.outline.copy(alpha = 0.14f), Offset(0f, h - 0.5f), Offset(w, h - 0.5f), 1f)
                        val minutes = (windowSeconds / 60).toInt()
                        for (m in 1 until minutes) drawLine(Palette.outline.copy(alpha = 0.04f), Offset(w * m / minutes, 0f), Offset(w * m / minutes, h), 1f)
                    }
                },
            )
        }
        Spacer(
            Modifier.fillMaxSize().live {
                val w = size.width
                val h = size.height
                val traces = Array(4) { Trace(w, h, windowSeconds, 1.6.dp.toPx()) }
                val fills = Array(4) { i -> current.getOrNull(i)?.let { android.graphics.LinearGradient(0f, 0f, 0f, h, it.color.copy(alpha = 0.24f).argb(), 0, android.graphics.Shader.TileMode.CLAMP) } }
                onDrawBehind {
                    motion.frame()
                    val now = motion.hostMillis() ?: return@onDrawBehind
                    val generation = motion.telemetry.generation
                    val top = scale().coerceAtLeast(1e-6f)
                    clipRect(0f, -4.dp.toPx(), w, h + 4.dp.toPx()) {
                        for ((i, s) in current.withIndex()) {
                            if (i >= 4) break
                            val trace = traces[i]
                            if (s.history.size == 0) continue
                            trace.update(s.history, generation, top, s.color, fills[i].takeIf { fill })
                            val shift = (w - (now - trace.anchor) * trace.pxPerMs).toFloat()
                            val headY = h - h * (s.head.value / top).coerceIn(0f, 1.04f)
                            translate(shift, 0f) { trace.draw(this) }
                            if (!trace.lastY.isNaN()) drawLine(s.color, Offset(shift + trace.lastX, trace.lastY), Offset(w, headY), 1.6.dp.toPx(), StrokeCap.Round)
                            if (dot) {
                                val at = Offset(w - 1.dp.toPx(), headY)
                                val ripple = motion.cycle(2.8)
                                if (ripple < 0.5f) {
                                    // One circle, scaled: a radius that changed every frame would be re-tessellated every frame.
                                    val grow = 1f + 5.2f * ripple
                                    scale(grow, at) { drawCircle(s.color.copy(alpha = 0.4f * (1f - ripple * 2)), 3.dp.toPx(), at, style = Stroke(1.dp.toPx() / grow)) }
                                }
                                drawCircle(s.color.copy(alpha = 0.25f), 4.5.dp.toPx(), at)
                                drawCircle(Palette.text.copy(alpha = 0.9f), 2.dp.toPx(), at)
                            }
                        }
                    }
                }
            },
        )
    }
}

/** One series' strokes in its newest sample's frame: x is 0 there and negative into the past. */
private class Trace(private val w: Float, private val h: Float, private val windowSeconds: Float, private val stroke: Float) {
    private val line = FloatArray(4 * 512)
    private val area = FloatArray(4 * 512)
    private var lines = 0
    private var columns = 0
    private var builtFor = -1
    private var builtScale = 0f
    val pxPerMs = w / (windowSeconds * 1000f)
    var anchor = 0L
        private set
    var lastX = 0f
        private set
    var lastY = Float.NaN
        private set
    private var column = 1f
    private val linePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE
        strokeCap = android.graphics.Paint.Cap.ROUND
        strokeWidth = stroke
    }
    private val areaPaint = android.graphics.Paint().apply {
        style = android.graphics.Paint.Style.STROKE
        strokeCap = android.graphics.Paint.Cap.BUTT
    }

    fun update(history: History, generation: Int, top: Float, color: Color, fill: android.graphics.Shader?) {
        if (builtFor == generation && abs(builtScale - top) <= top * 0.004f) return
        builtFor = generation
        builtScale = top
        linePaint.color = color.argb()
        areaPaint.shader = fill
        anchor = history.millisAt(history.size - 1)
        // One point per bucket of time, the bucket's highest sample, so a spike survives and the line holds still as it scrolls.
        val bucketMs = max(1_000L, (windowSeconds * 1000 / (w / 1.5f)).toLong())
        column = bucketMs * pxPerMs
        areaPaint.strokeWidth = column
        val oldest = anchor - (windowSeconds * 1000).toLong() - bucketMs * 2
        lines = 0
        columns = if (fill == null) -1 else 0
        var px = Float.NaN
        var py = Float.NaN
        var bucket = Long.MIN_VALUE
        var most = Float.NaN
        var x = 0f
        fun flush() {
            if (bucket == Long.MIN_VALUE) return
            if (most.isNaN()) {
                px = Float.NaN
                return
            }
            val y = h - h * (most / top).coerceIn(0f, 1.04f)
            if (!px.isNaN() && lines + 4 <= line.size) {
                line[lines++] = px
                line[lines++] = py
                line[lines++] = x
                line[lines++] = y
            }
            if (columns >= 0 && columns + 4 <= area.size) {
                area[columns++] = x
                area[columns++] = y
                area[columns++] = x
                area[columns++] = h
            }
            px = x
            py = y
        }
        for (i in 0 until history.size) {
            val t = history.millisAt(i)
            if (t < oldest) continue
            val b = t / bucketMs
            if (b != bucket) {
                flush()
                bucket = b
                most = Float.NaN
            }
            val v = history.valueAt(i)
            if (!v.isNaN() && (most.isNaN() || v > most)) most = v
            x = -(anchor - t) * pxPerMs
        }
        flush()
        lastX = x
        lastY = if (history.valueAt(history.size - 1).isNaN()) Float.NaN else py
    }

    fun draw(scope: DrawScope) {
        val canvas = scope.drawContext.canvas.nativeCanvas
        if (columns > 0) canvas.drawLines(area, 0, columns, areaPaint)
        if (lines > 0) canvas.drawLines(line, 0, lines, linePaint)
    }
}

/** Draws text that changes every frame from glyphs measured once, each in a fixed cell, so nothing is laid out per frame. */
class Glyphs(private val measurer: TextMeasurer, private val style: TextStyle) {
    private val cache = HashMap<Char, TextLayoutResult>()

    fun of(c: Char): TextLayoutResult = cache.getOrPut(c) { measurer.measure(c.toString(), style) }

    /** The cell every digit takes: the widest digit's advance. */
    val cell: Float by lazy { (0..9).maxOf { of('0' + it).size.width }.toFloat() }

    val height: Float get() = of('0').size.height.toFloat()

    /** The font size in px. */
    val em: Float by lazy { with(of('0').layoutInput.density) { style.fontSize.toPx() } }

    /** Where the digits' ink starts below a line's top, and how tall it is: figures sit in a box with no empty line above or below. */
    val inkTop: Float by lazy { of('0').firstBaseline - 0.75f * em }
    val inkHeight: Float by lazy { 0.78f * em }

    /** The baseline, measured from the ink's top. */
    val inkBaseline: Float get() = of('0').firstBaseline - inkTop

    fun width(text: String): Float = text.sumOf { (if (it.isDigit()) cell else of(it).size.width.toFloat()).toDouble() }.toFloat()

    /** Draws [text] with its left edge at [x] and its digits' ink top at [y]. */
    fun drawInk(scope: DrawScope, text: String, x: Float, y: Float, color: Color) = draw(scope, text, x, y - inkTop, color)

    /** Draws [text] with its left edge at [x] and its line's top at [y]. */
    fun draw(scope: DrawScope, text: String, x: Float, y: Float, color: Color) {
        var at = x
        for (ch in text) {
            val layout = of(ch)
            val w = if (ch.isDigit()) cell else layout.size.width.toFloat()
            scope.drawText(layout, color, Offset(at + (w - layout.size.width) / 2, y))
            at += w
        }
    }
}

@Composable
fun rememberGlyphs(style: TextStyle): Glyphs {
    val measurer = rememberTextMeasurer()
    return remember(style) { Glyphs(measurer, style) }
}

/**
 * Text that rolls like an odometer: when a character changes, the old one slides up and fades as
 * the new one rises in, ones first, 30 ms apart. Width never changes (tabular cells).
 */
@Composable
fun Rolling(text: String, style: TextStyle, modifier: Modifier = Modifier, color: Color = style.color, alpha: (Int) -> Float = { 1f }) {
    val motion = LocalMotion.current
    val glyphs = rememberGlyphs(style)
    val latest by rememberUpdatedState(text)
    val roll = remember { Roll() }
    Spacer(
        modifier.live {
            onDrawBehind {
                // Between rolls nothing moves: read the clock only while a roll runs (or the colon breathes).
                val now = roll.peek(motion)
                roll.see(latest, now)
                val h = glyphs.inkHeight
                var x = 0f
                val cur = roll.current
                for (i in cur.indices) {
                    val ch = cur[i]
                    val w = if (ch.isDigit()) glyphs.cell else glyphs.of(ch).size.width.toFloat()
                    val old = roll.previous.getOrNull(i)
                    val stagger = (cur.length - 1 - i) * 0.03
                    val p = if (old != null && old != ch) ease(((now - roll.changedAt - stagger) / 0.42).toFloat()) else 1f
                    if (p < 1f) motion.frame()
                    val a = alpha(i)
                    clipRect(x, -2f, x + w, h + 2f) {
                        if (p < 1f && old != null) glyphs.drawInk(this, old.toString(), x, -p * h * 0.9f, color.copy(alpha = color.alpha * a * (1f - p)))
                        glyphs.drawInk(this, ch.toString(), x, (1f - p) * h * 0.9f, color.copy(alpha = color.alpha * a * p))
                    }
                    x += w
                }
            }
        },
    )
}

private class Roll {
    var current = ""
    var previous = ""
    var changedAt = -10.0
    private var last = 0.0

    /** The time now, subscribing to frames only while a roll can still be running. */
    fun peek(motion: Motion): Double {
        val rolling = last - changedAt < ROLL_SECONDS
        last = if (rolling || changedAt < 0) motion.seconds() else motion.secondsQuietly()
        return last
    }

    fun see(text: String, now: Double) {
        if (text == current) return
        // The first text shows at once; later ones roll.
        previous = if (current.isEmpty()) text else current
        current = text
        changedAt = now
    }
}

/** A glide outside the Telemetry, stepped by the panel's clock while it is shown: a feed meter's fill. */
@Composable
fun rememberGlide(target: Float, stiffness: Float = 60f): Glide {
    val motion = LocalMotion.current
    val glide = remember { Glide(stiffness = stiffness) }
    DisposableEffect(glide) {
        motion.extra += glide
        onDispose { motion.extra -= glide }
    }
    SideEffect { glide.aim(target) }
    return glide
}

/** A faux equaliser, labelled as ambient: slow sines, not a spectrum. Flat and dim when paused. */
@Composable
fun Equaliser(playing: Boolean, modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    val live by rememberUpdatedState(playing)
    Box(
        modifier.live {
            val bar = 3.dp.toPx()
            val gap = 2.5.dp.toPx()
            onDrawBehind {
                val t = motion.seconds()
                for (i in 0 until 4) {
                    val level = if (live) (0.35 + 0.3 * sin(t * (2.1 + i * 0.83) + i * 1.7) + 0.25 * sin(t * (3.7 - i * 0.6) + i)).toFloat().coerceIn(0.12f, 1f) else 0.14f
                    val x = i * (bar + gap) + bar / 2
                    val bottom = size.height - bar / 2
                    drawLine((if (live) Palette.mint else Palette.muted).copy(alpha = if (live) 0.85f else 0.5f), Offset(x, bottom), Offset(x, bottom - (size.height - bar) * level), bar, StrokeCap.Round)
                }
            }
        },
    )
}
