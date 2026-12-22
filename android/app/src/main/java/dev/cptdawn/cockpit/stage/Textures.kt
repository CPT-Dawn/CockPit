package dev.cptdawn.cockpit.stage

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.opengl.GLES30
import android.opengl.GLUtils
import androidx.compose.ui.geometry.Rect
import java.nio.ByteBuffer
import java.util.Random
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/** The width and height of the noise tile, in texels. */
private const val NOISE = 256

/**
 * A tile of noise the shaders read everything cloudy from, so a cloud costs them a lookup rather
 * than arithmetic: billows in red and green, folded ridges in blue, plain static in alpha.
 */
internal fun noiseTexture(): Int {
    val billows = layered(seed = 7L, cells = 4, ridged = false)
    val masses = layered(seed = 23L, cells = 3, ridged = false)
    val ridges = layered(seed = 41L, cells = 4, ridged = true)
    val static = Random(5L)
    val bytes = ByteBuffer.allocateDirect(NOISE * NOISE * 4)
    for (i in 0 until NOISE * NOISE) {
        bytes.put((billows[i] * 255).toInt().toByte()).put((masses[i] * 255).toInt().toByte()).put((ridges[i] * 255).toInt().toByte()).put(static.nextInt(256).toByte())
    }
    bytes.position(0)
    val texture = newTexture(GLES30.GL_LINEAR_MIPMAP_LINEAR, GLES30.GL_REPEAT)
    GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, NOISE, NOISE, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, bytes)
    GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
    return texture
}

/** Five octaves of gradient noise that tiles, spread over 0 to 1; [ridged] folds each octave into crests. */
private fun layered(seed: Long, cells: Int, ridged: Boolean): FloatArray {
    val random = Random(seed)
    val shuffled = (0 until 256).shuffled(random).toIntArray()
    fun corner(x: Int, y: Int, dx: Float, dy: Float): Float =
        when (shuffled[(shuffled[x and 255] + y) and 255] and 7) {
            0 -> dx + dy
            1 -> dx - dy
            2 -> -dx + dy
            3 -> -dx - dy
            4 -> 1.4f * dx
            5 -> -1.4f * dx
            6 -> 1.4f * dy
            else -> -1.4f * dy
        }
    fun fade(t: Float) = t * t * t * (t * (t * 6 - 15) + 10)
    val out = FloatArray(NOISE * NOISE)
    for (octave in 0 until 5) {
        val n = cells shl octave
        val strength = 1f / (1 shl octave)
        for (y in 0 until NOISE) {
            val fy = y * n / NOISE.toFloat()
            val y0 = fy.toInt()
            val dy = fy - y0
            val v = fade(dy)
            for (x in 0 until NOISE) {
                val fx = x * n / NOISE.toFloat()
                val x0 = fx.toInt()
                val dx = fx - x0
                val u = fade(dx)
                val x1 = (x0 + 1) % n
                val y1 = (y0 + 1) % n
                val salt = octave * 37
                val top = corner(x0 + salt, y0, dx, dy).let { it + (corner(x1 + salt, y0, dx - 1, dy) - it) * u }
                val bottom = corner(x0 + salt, y1, dx, dy - 1).let { it + (corner(x1 + salt, y1, dx - 1, dy - 1) - it) * u }
                val value = top + (bottom - top) * v
                out[y * NOISE + x] += strength * if (ridged) 1f - 2f * abs(value) else value
            }
        }
    }
    val least = out.min()
    val span = out.max() - least
    for (i in out.indices) out[i] = (out[i] - least) / span
    return out
}

/**
 * The glass and its dimming as the shaders read them. The glass takes every pixel of the screen to
 * make and changes only with the view, but words change width while the picture moves, so their
 * shade is laid over the small dimming alone.
 */
internal class Glass(val texture: Int, val shade: Int) {
    private var panes: List<Rect>? = null
    private var words: List<Rect>? = null
    private var bare = ByteArray(0)
    private val told = FloatArray(SHADE_WIDTH * SHADE_HEIGHT)

    /** Forgets what the textures hold: they are new, or the screen is. */
    fun forget() {
        panes = null
    }

    /** Brings the textures up to [panes] and [words] on a screen of [width] by [height]. */
    fun keep(width: Int, height: Int, panes: List<Rect>, words: List<Rect>) {
        val same = panes == this.panes
        if (same && words == this.words) return
        if (!same) bare = fillGlass(texture, width, height, panes)
        this.panes = panes
        this.words = words
        shadeWords(told, words)
        val dimmed = bare.copyOf()
        for (i in told.indices) if (told[i] < 1f) dimmed[i * 4] = ((bare[i * 4].toInt() and 0xFF) * told[i]).toInt().toByte()
        pour(shade, SHADE_WIDTH, SHADE_HEIGHT, dimmed)
    }
}

/** How far from a word its shade reaches, in design pixels. */
private const val SHADE_REACH = 30f

/** Fills [told] with how much of the sky passes beside [words]: they stand in a soft shade of their own, so no gas ever drowns them. */
internal fun shadeWords(told: FloatArray, words: List<Rect>) {
    told.fill(1f)
    val cellX = 1280f / SHADE_WIDTH
    val cellY = 800f / SHADE_HEIGHT
    for (r in words) {
        val top = ((r.top - SHADE_REACH) / cellY).toInt().coerceIn(0, SHADE_HEIGHT)
        val bottom = ((r.bottom + SHADE_REACH) / cellY).toInt().coerceIn(-1, SHADE_HEIGHT - 1)
        val left = ((r.left - SHADE_REACH) / cellX).toInt().coerceIn(0, SHADE_WIDTH)
        val right = ((r.right + SHADE_REACH) / cellX).toInt().coerceIn(-1, SHADE_WIDTH - 1)
        for (y in top..bottom) for (x in left..right) {
            val px = (x + .5f) * cellX
            val py = (y + .5f) * cellY
            val away = maxOf(maxOf(r.left - px, px - r.right), maxOf(r.top - py, py - r.bottom), 0f)
            val near = (1f - away / SHADE_REACH).coerceIn(0f, 1f)
            val passes = 1f - .42f * near * near * (3 - 2 * near)
            val i = y * SHADE_WIDTH + x
            if (passes < told[i]) told[i] = passes
        }
    }
}

/**
 * The glass of [panes] as the ground shader reads it, a texel a pixel: how much glass covers it in
 * red, its lit edge and the sheen under it in green, a grain that hides banding in blue, and the
 * shadow round it in alpha. Returns the glass's dimming, a quarter of the size: how much of the
 * sky passes, the cover, and which way the edge bends what lies behind it.
 */
private fun fillGlass(texture: Int, width: Int, height: Int, panes: List<Rect>): ByteArray {
    val s = width / 1280f
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    bitmap.eraseColor(android.graphics.Color.BLACK)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD) }
    fun red(v: Float) = android.graphics.Color.rgb((v * 255).toInt(), 0, 0)
    fun green(v: Float) = android.graphics.Color.rgb(0, (v * 255).toInt(), 0)
    for (pane in panes) {
        val r = RectF(pane.left * s, pane.top * s, pane.right * s, pane.bottom * s)
        val round = PANE_RADIUS * s
        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.color = android.graphics.Color.rgb(0, 0, 210)
        paint.maskFilter = BlurMaskFilter(14f * s, BlurMaskFilter.Blur.NORMAL)
        canvas.drawRoundRect(RectF(r.left, r.top + 4 * s, r.right, r.bottom + 6 * s), round, round, paint)
        paint.maskFilter = null
        paint.color = red(1f)
        canvas.drawRoundRect(r, round, round, paint)
        // Lit from above: a sheen that falls off under the top edge, and an edge brightest along it.
        paint.shader = LinearGradient(0f, r.top, 0f, r.top + 46f * s, green(.13f), green(0f), Shader.TileMode.CLAMP)
        canvas.drawRoundRect(r, round, round, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.2f * s
        val inset = RectF(r.left + .6f * s, r.top + .6f * s, r.right - .6f * s, r.bottom - .6f * s)
        paint.shader = LinearGradient(0f, r.top, 0f, r.bottom, intArrayOf(green(.80f), green(.30f), green(.20f)), floatArrayOf(0f, .35f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRoundRect(inset, round, round, paint)
    }
    val pixels = IntArray(width * height)
    bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
    bitmap.recycle()
    val packed = ByteArray(width * height * 4)
    var seed = 0x2545F491
    for (i in pixels.indices) {
        seed = seed xor (seed shl 13)
        seed = seed xor (seed ushr 17)
        seed = seed xor (seed shl 5)
        val c = pixels[i]
        val cover = (c shr 16 and 0xFF) / 255f
        val edge = (c shr 8 and 0xFF) / 255f
        // The grain, about two steps of the screen's eight bits either way, over an offset the shader takes off again.
        val grain = (seed ushr 11 and 0xFF) / 255f * .0157f
        packed[i * 4] = level(cover * .024f + edge * .13f + grain)
        packed[i * 4 + 1] = level(cover * .040f + edge * .17f + grain)
        packed[i * 4 + 2] = level(cover * .064f + edge * .22f + grain)
        packed[i * 4 + 3] = level(edge)
    }
    pour(texture, width, height, packed)
    // The glass's dimming is soft, so a quarter of the size holds it: how much of the sky passes, and the cover.
    val small = ByteArray(SHADE_WIDTH * SHADE_HEIGHT * 4)
    for (y in 0 until SHADE_HEIGHT) for (x in 0 until SHADE_WIDTH) {
        val c = pixels[(y * height / SHADE_HEIGHT + height / SHADE_HEIGHT / 2) * width + x * width / SHADE_WIDTH + width / SHADE_WIDTH / 2]
        val cover = (c shr 16 and 0xFF) / 255f
        val shadow = (c and 0xFF) / 255f
        val i = (y * SHADE_WIDTH + x) * 4
        val px = (x + .5f) * 1280f / SHADE_WIDTH
        val py = (y + .5f) * 800f / SHADE_HEIGHT
        small[i] = level(cover * .62f + (1f - cover) * (1f - shadow * .55f))
        small[i + 1] = level(cover)
        // The glass is thick at its edge and bends what lies behind it: which way and how far, a half being not at all.
        var bendX = 0f
        var bendY = 0f
        panes.firstOrNull { px >= it.left && px <= it.right && py >= it.top && py <= it.bottom }?.let { r ->
            val near = floatArrayOf(px - r.left, r.right - px, py - r.top, r.bottom - py)
            fun bend(d: Float) = (1f - d / GLASS_EDGE).coerceIn(0f, 1f).let { it * it }
            bendX = bend(near[1]) - bend(near[0])
            bendY = bend(near[3]) - bend(near[2])
        }
        small[i + 2] = level(.5f + .5f * bendX)
        small[i + 3] = level(.5f + .5f * bendY)
    }
    return small
}

/** How far in from its edge a pane's glass bends the light, in design pixels. */
private const val GLASS_EDGE = 26f

private const val SHADE_WIDTH = 320
private const val SHADE_HEIGHT = 200

private fun level(v: Float): Byte = (v * 255f + .5f).toInt().coerceIn(0, 255).toByte()

private fun pour(texture: Int, width: Int, height: Int, packed: ByteArray) {
    val bytes = ByteBuffer.allocateDirect(packed.size)
    bytes.put(packed).position(0)
    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
    GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, width, height, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, bytes)
}

/** The corner radius of the console's panes, in design pixels. */
const val PANE_RADIUS = 14f

/** A glyph in the [Atlas]: its texture box, its size and place about its pen position in pixels, and how far the pen moves on. */
internal class Glyph(val u0: Float, val v0: Float, val u1: Float, val v1: Float, val left: Float, val top: Float, val width: Float, val height: Float, val advance: Float)

/**
 * The glyphs of every figure the stage writes, drawn by Android at the size they show, so they are
 * as crisp as the text Compose sets beside them. A glyph is added the first time it is written.
 */
internal class Atlas(private val resources: Resources, private val scale: Float) {
    private val bitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ALPHA_8)
    private val canvas = Canvas(bitmap)
    private val paints = HashMap<Face, Paint>()
    private val glyphs = HashMap<Face, HashMap<Char, Glyph>>()
    private val cells = HashMap<Face, Float>()
    private var x = 1
    private var y = 1
    private var row = 0
    private var dirty = true

    val texture = newTexture(GLES30.GL_LINEAR, GLES30.GL_CLAMP_TO_EDGE)

    /** Gives its texture back. */
    fun free() = GLES30.glDeleteTextures(1, intArrayOf(texture), 0)

    private fun paint(face: Face) = paints.getOrPut(face) {
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = resources.getFont(face.font)
            textSize = face.size * scale
            fontFeatureSettings = "tnum"
            color = android.graphics.Color.WHITE
        }
    }

    fun glyph(face: Face, c: Char): Glyph = glyphs.getOrPut(face) { HashMap() }.getOrPut(c) {
        val paint = paint(face)
        val text = c.toString()
        val bounds = android.graphics.Rect()
        paint.getTextBounds(text, 0, 1, bounds)
        val w = bounds.width() + 2
        val h = bounds.height() + 2
        if (x + w > SIZE) {
            x = 1
            y += row + 1
            row = 0
        }
        if (y + h <= SIZE) {
            canvas.drawText(text, (x + 1 - bounds.left).toFloat(), (y + 1 - bounds.top).toFloat(), paint)
            dirty = true
        }
        val s = SIZE.toFloat()
        val made = Glyph(x / s, y / s, (x + w) / s, (y + h) / s, (bounds.left - 1) / scale, (bounds.top - 1) / scale, w / scale, h / scale, ceil(paint.measureText(text) + face.spacing * face.size * scale) / scale)
        x += w + 1
        row = maxOf(row, h)
        made
    }

    /** The one width every digit of [face] stands in: the widest digit's. */
    fun cell(face: Face): Float = cells.getOrPut(face) { ('0'..'9').maxOf { glyph(face, it).advance } }

    fun advance(face: Face, c: Char): Float = if (c in '0'..'9') cell(face) else glyph(face, c).advance

    /** How wide the part of [text] from [from] to [to] stands. */
    fun width(face: Face, text: CharSequence, from: Int, to: Int): Float {
        var width = 0f
        for (i in from until to) width += advance(face, text[i])
        return width
    }

    /** Hands any new glyph to the GPU. */
    fun upload() {
        if (!dirty) return
        dirty = false
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
    }

    private companion object {
        /** Room for every size of digit the views write, Standby's clock being 176 px high. */
        const val SIZE = 1024
    }
}

/** [value] on the nearest whole pixel at [scale]. */
internal fun snapped(value: Float, scale: Float): Float = floor(value * scale + .5f) / scale
