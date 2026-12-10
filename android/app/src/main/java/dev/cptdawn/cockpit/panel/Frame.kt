package dev.cptdawn.cockpit.panel

import android.graphics.Bitmap
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.DrawResult
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.cptdawn.cockpit.Telemetry
import java.util.Random
import kotlinx.coroutines.delay
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** The design space: inside the frame 1 dp is one design pixel, scaled to fill the tablet. */
const val DESIGN_WIDTH = 1280f
const val DESIGN_HEIGHT = 800f

/** A panel's place in the design space, in dp. */
data class Area(val x: Float, val y: Float, val width: Float, val height: Float) {
    val right get() = x + width
    val bottom get() = y + height
}

/**
 * The panel's one clock. A single frame loop steps every glide and writes the frame time; a
 * drawing that reads it redraws each frame, everything else stays recorded. Ambient motion
 * derives its phase from it.
 */
@Stable
class Motion(val telemetry: Telemetry) {
    private val frameNanos = mutableLongStateOf(0L)
    private val beatCount = androidx.compose.runtime.mutableIntStateOf(0)
    private var origin = 0L

    /** The frame's time on System.nanoTime's timeline; reading it subscribes the caller to every frame. */
    fun frame(): Long = frameNanos.longValue

    /** Counts the Snapshots heard; a still drawing reads it to wake when one may have moved it. */
    fun beat(): Int = beatCount.intValue

    /** Seconds since the panel started. */
    fun seconds(): Double = (frame() - origin) / 1e9

    /** The same, without subscribing the caller to every frame. */
    fun secondsQuietly(): Double = (androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation { frameNanos.longValue } - origin) / 1e9

    /** How far through a cycle of [period] seconds the panel is now, 0 until 1. */
    fun cycle(period: Double): Float = ((seconds() % period) / period).toFloat()

    /** A slow sine between 0 and 1 with the given [period], offset by [phase] (0 to 1). */
    fun breathe(period: Double, phase: Float = 0f): Float = (0.5 + 0.5 * sin((seconds() / period + phase) * 2 * Math.PI)).toFloat()

    /** The Host's time now in epoch milliseconds, run on from the last Snapshot; null before any. */
    fun hostMillis(): Double? {
        val at = telemetry.heardAt ?: return null
        return at.toEpochMilli() + (frame() - telemetry.heardNanos) / 1e6
    }

    internal fun tick(nanos: Long) {
        val last = frameNanos.longValue
        if (origin == 0L) origin = nanos
        // A long pause (the app in the background) does not fling the glides.
        val seconds = if (last == 0L) 0f else ((nanos - last) / 1e9f).coerceIn(0f, 0.1f)
        telemetry.step(seconds)
        if (beatCount.intValue != telemetry.generation) beatCount.intValue = telemetry.generation
        frameNanos.longValue = nanos
    }
}

val LocalMotion = staticCompositionLocalOf<Motion> { error("no Motion: put the panel inside Instruments") }

/**
 * Which part of the panel a composition draws. Android 8.1's renderer replays every draw of the
 * window each frame, and Compose cannot keep a layer's pixels there, so the tablet stacks two
 * views of the same layout: [STILL] in a hardware layer that re-renders only when its text
 * changes, and [LIVE] on top, which holds only what moves. [ALL] draws both, for tests.
 */
enum class Pass { ALL, STILL, LIVE }

val LocalPass = staticCompositionLocalOf { Pass.ALL }

/** The scrim's opacity over the panel, for what draws above the window, which the scrim cannot cover (see RotorSurface). */
val LocalScrim = compositionLocalOf { 0f }

/** Draws [block] in its own layer, except in the still pass. */
@Composable
fun Modifier.live(block: CacheDrawScope.() -> DrawResult): Modifier = if (LocalPass.current == Pass.STILL) this else graphicsLayer().drawWithCache(block)

/** Draws [block], except in the live pass. */
@Composable
fun Modifier.still(block: CacheDrawScope.() -> DrawResult): Modifier = if (LocalPass.current == Pass.LIVE) this else drawWithCache(block)

/** Runs the frame loop while the panel is shown, every frame or, with [maxFps], at most that often. */
@Composable
fun rememberMotion(telemetry: Telemetry, maxFps: Int? = null): Motion {
    val motion = remember(telemetry) { Motion(telemetry) }
    // The still pass never moves, so only one loop steps the Telemetry.
    if (LocalPass.current != Pass.STILL) {
        LaunchedEffect(motion, maxFps) {
            if (maxFps == null) {
                while (true) withFrameNanos { motion.tick(it) }
            }
            // A step comes no sooner than a frame's span after the last, less a little for vsync
            // jitter: at 60 Hz a 30 fps cap takes every other frame. Resting half the span after a
            // step spares the loop the frame in between.
            val span = 1_000_000_000L / maxFps
            var last = 0L
            while (true) {
                val stepped = withFrameNanos { now ->
                    val due = last == 0L || now - last >= span - span / 8
                    if (due) {
                        motion.tick(now)
                        last = now
                    }
                    due
                }
                if (stepped) delay(span / 2_000_000)
            }
        }
    }
    return motion
}

/**
 * The 1280x800 design space scaled to fill the screen, its backdrop baked once, the whole
 * frame orbiting a pixel or two every 90 s against burn-in.
 */
@Composable
fun DesignFrame(panels: List<Area>, accented: List<Area>, hostSeconds: Long, ambient: Boolean = true, content: @Composable BoxScope.() -> Unit) {
    val pass = LocalPass.current
    BoxWithConstraints(Modifier.fillMaxSize().still { onDrawBehind { drawRect(Palette.void) } }, contentAlignment = Alignment.Center) {
        val scale = min(constraints.maxWidth / DESIGN_WIDTH, constraints.maxHeight / DESIGN_HEIGHT)
        // Both passes walk the orbit by the Host's time, so they never part by a pixel.
        val (dx, dy) = ORBIT[orbitStep(hostSeconds).mod(ORBIT.size.toLong()).toInt()]
        CompositionLocalProvider(LocalDensity provides Density(scale, 1f)) {
            val (screen, audited) = auditArea()
            Box(
                Modifier
                    .requiredSize(DESIGN_WIDTH.dp, DESIGN_HEIGHT.dp)
                    .then(audited)
                    .graphicsLayer {
                        translationX = dx.toFloat()
                        translationY = dy.toFloat()
                    },
            ) {
                if (pass != Pass.LIVE) Backdrop(panels, accented)
                if (ambient && pass != Pass.STILL) Ambient()
                CompositionLocalProvider(LocalScreen provides screen) { content() }
            }
        }
    }
}

/** How long the frame rests at each step of its orbit. */
const val ORBIT_SECONDS = 90L

/** The orbit's step at [hostSecond]: it moves on once every [ORBIT_SECONDS]. */
fun orbitStep(hostSecond: Long): Long = Math.floorDiv(hostSecond, ORBIT_SECONDS)

/** Whole-pixel offsets the frame walks through, never more than 2 px from home. */
private val ORBIT = listOf(0 to 0, 1 to 0, 1 to 1, 0 to 1, -1 to 1, -1 to 0, -1 to -1, 0 to -1, 1 to -1, 2 to 0, 0 to 2, -2 to 0, 0 to -2)

/** Places a panel's content at its [area]. */
fun Modifier.at(area: Area): Modifier = absoluteOffset(area.x.dp, area.y.dp).size(area.width.dp, area.height.dp)

/**
 * Background, vignette, scanlines, grain and every panel's glass, baked once into one bitmap at
 * the screen's size: the whole look costs a single image draw a frame.
 */
@Composable
private fun Backdrop(panels: List<Area>, accented: List<Area>) {
    val baked = remember(panels, accented) { arrayOfNulls<androidx.compose.ui.graphics.ImageBitmap>(1) }
    Box(
        Modifier.fillMaxSize().drawBehind {
            val w = size.width.toInt().coerceAtLeast(1)
            val h = size.height.toInt().coerceAtLeast(1)
            val image = baked[0]?.takeIf { it.width == w && it.height == h } ?: bake(w, h, panels, accented).asImageBitmap().also { baked[0] = it }
            drawImage(image)
        },
    )
}

private fun bake(width: Int, height: Int, panels: List<Area>, accented: List<Area>): Bitmap {
    val s = width / DESIGN_WIDTH
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bitmap)
    // Dithered gradients, so the dark ramps never band on the 8-bit panel.
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    paint.shader = LinearGradient(0f, 0f, 0f, height.toFloat(), Palette.deep.toArgb(), Palette.void.toArgb(), Shader.TileMode.CLAMP)
    canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
    // Two faint nebula pools: mint behind the reactor, violet over the top right.
    for ((center, radius, tint) in listOf(Triple(Offset(190f * s, 300f * s), 560f * s, Palette.mint.copy(alpha = 0.07f)), Triple(Offset(1120f * s, 40f * s), 600f * s, Palette.violet.copy(alpha = 0.06f)))) {
        paint.shader = RadialGradient(center.x, center.y, radius, intArrayOf(tint.toArgb(), tint.copy(alpha = tint.alpha * 0.35f).toArgb(), 0), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
    }
    // Scanlines: one pixel in three, barely there.
    paint.shader = null
    paint.color = Color(0xFFDDE8FF).copy(alpha = 0.035f).toArgb()
    paint.strokeWidth = 1f
    var y = 0.5f
    while (y < height) {
        canvas.drawLine(0f, y, width.toFloat(), y, paint)
        y += 3f
    }
    // Grain: a small tile of noise, repeated; it also hides what banding is left.
    val tile = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
    var seed = 0x2545F491
    val grain = IntArray(64 * 64) {
        seed = seed xor (seed shl 13)
        seed = seed xor (seed ushr 17)
        seed = seed xor (seed shl 5)
        val light = seed and 1 == 0
        (((seed ushr 8) and 0x0F) shl 24) or (if (light) 0xFFFFFF else 0x000000)
    }
    tile.setPixels(grain, 0, 64, 0, 0, 64, 64)
    paint.shader = android.graphics.BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    paint.alpha = 0x40
    canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
    paint.alpha = 0xFF
    // A soft vignette.
    paint.shader = RadialGradient(width / 2f, height / 2f, maxOf(width, height) * 0.72f, intArrayOf(0, 0, Color.Black.copy(alpha = 0.42f).toArgb()), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
    canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
    paint.shader = null
    for (area in panels) glass(canvas, paint, area, s, accent = area in accented)
    return bitmap
}

/** Smoked glass without blur: a tinted gradient, a hairline edge lit from above, a top highlight, brackets on the hero panels. */
private fun glass(canvas: android.graphics.Canvas, paint: Paint, area: Area, s: Float, accent: Boolean) {
    val rect = RectF(area.x * s, area.y * s, area.right * s, area.bottom * s)
    val radius = 12f * s
    paint.style = Paint.Style.FILL
    paint.shader = LinearGradient(0f, rect.top, 0f, rect.bottom, Palette.glassTop.copy(alpha = 0.86f).toArgb(), Palette.glassBottom.copy(alpha = 0.9f).toArgb(), Shader.TileMode.CLAMP)
    canvas.drawRoundRect(rect, radius, radius, paint)
    // The edge: brighter along the top, as if lit from above, fading down the sides.
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 1f * s
    val inset = RectF(rect.left + 0.5f * s, rect.top + 0.5f * s, rect.right - 0.5f * s, rect.bottom - 0.5f * s)
    paint.shader = LinearGradient(0f, rect.top, 0f, rect.bottom, Palette.outline.copy(alpha = 0.22f).toArgb(), Palette.outline.copy(alpha = 0.08f).toArgb(), Shader.TileMode.CLAMP)
    canvas.drawRoundRect(inset, radius, radius, paint)
    paint.shader = LinearGradient(rect.left, 0f, rect.right, 0f, intArrayOf(0, Color.White.copy(alpha = 0.10f).toArgb(), 0), floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP)
    canvas.drawLine(rect.left + radius, rect.top + 1.5f * s, rect.right - radius, rect.top + 1.5f * s, paint)
    paint.shader = null
    if (accent) {
        paint.color = Palette.mint.copy(alpha = 0.45f).toArgb()
        paint.strokeWidth = 1.5f * s
        paint.strokeCap = Paint.Cap.ROUND
        val arm = 14f * s
        val o = 5f * s
        for ((x, y, dx, dy) in listOf(listOf(rect.left + o, rect.top + o, 1f, 1f), listOf(rect.right - o, rect.top + o, -1f, 1f), listOf(rect.left + o, rect.bottom - o, 1f, -1f), listOf(rect.right - o, rect.bottom - o, -1f, -1f))) {
            canvas.drawLine(x, y, x + arm * dx, y, paint)
            canvas.drawLine(x, y, x, y + arm * dy, paint)
        }
    }
}

/**
 * Calm motion behind everything: a faint band of light crossing the screen every 45 s, under
 * 4 % alpha so it never visibly crosses a label. It is a kept layer that only moves.
 */
@Composable
private fun Ambient() {
    val motion = LocalMotion.current
    Box(
        Modifier
            .size(BAND_WIDTH.dp, DESIGN_HEIGHT.dp)
            .graphicsLayer {
                // Its own layer: the band is drawn once and only slides, one texture a frame.
                compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen
                translationX = (-BAND_WIDTH + motion.cycle(45.0) * (DESIGN_WIDTH + BAND_WIDTH)).dp.toPx()
            }
            .drawWithCache {
                val band = Brush.horizontalGradient(listOf(Color.Transparent, Palette.cyan.copy(alpha = 0.035f), Color.Transparent))
                onDrawBehind { drawRect(band) }
            },
    )
}

private const val BAND_WIDTH = 160f
