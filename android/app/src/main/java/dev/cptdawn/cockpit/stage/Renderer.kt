package dev.cptdawn.cockpit.stage

import android.content.res.Resources
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.style.TextAlign
import dev.cptdawn.cockpit.Glide
import dev.cptdawn.cockpit.HISTORY_WINDOW
import dev.cptdawn.cockpit.Telemetry
import dev.cptdawn.cockpit.View
import dev.cptdawn.cockpit.panel.edgeGlow
import dev.cptdawn.cockpit.panel.loadColor
import java.util.Random
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

private const val WIDE = 1280f
private const val HIGH = 800f

/** The star's heart: the middle of the windshield. */
private const val STAR_X = 640f

/** How long the full view takes to light up, and how fast its shock front crosses the screen, in pixels a second. */
private const val IGNITION = 1.5f
private const val FRONT = 900f

private const val TAU = (2 * PI).toFloat()

/** The square the corona and its dial are drawn in. */
private const val ECLIPSE_WIDE = 320

private val INK = Color(0xFFE6EEF7)
private val ICE = Color(0xFFBFD8FF)
private val SLATE = Color(0xFF9AA9BC)
private val MINT = Color(0xFF4CF5B5)

/**
 * Draws the stage, on the surface's own thread and at its own pace: it alone steps the Telemetry,
 * so a Snapshot that keeps the UI thread busy never holds up a needle. Each frame it draws the
 * nebula small, everything that glows small and blurs that into the bloom, then the ground (nebula,
 * glass and bloom in one pass) and over it the worlds, the charts, the bars and the figures.
 */
internal class Renderer(private val stage: Stage, private val telemetry: Telemetry, private val resources: Resources) : GLSurfaceView.Renderer {
    private lateinit var square: Square
    private lateinit var nebula: Program
    private lateinit var blend: Program
    private lateinit var ground: Program
    private lateinit var waking: Program
    private lateinit var down: Program
    private lateinit var up: Program
    private lateinit var corona: Program
    private lateinit var dial: Program
    private lateinit var eclipse: Program
    private lateinit var moon: Program
    private lateinit var giant: Program
    private lateinit var ocean: Program
    private lateinit var world: Program
    private lateinit var rotor: Program
    private lateinit var limb: Program
    private lateinit var boxes: Program
    private lateinit var ribbons: Program
    private lateinit var glyphs: Program

    /** What lies behind the worlds, over the ground: stars, streams, the album's aurora. */
    private lateinit var behind: Batch
    private lateinit var front: Batch
    private lateinit var strips: Batch
    private lateinit var letters: Batch
    private lateinit var atlas: Atlas

    private lateinit var sky: Target
    private lateinit var glow: Target
    private lateinit var glowHalf: Target
    private lateinit var glowQuarter: Target
    private lateinit var glowBack: Target
    private lateinit var under: Target
    private lateinit var coronaLight: Target
    private lateinit var dialFace: Target

    private var noise = 0
    private var map = 0
    private var shade = 0
    private var mapped: List<Rect>? = null

    /** The disc, the rim and the count of cores the dial was drawn for. */
    private var dialled = Triple(0f, 0f, 0f)

    /** Whether the whole nebula is drawn this frame; else one half of it, by turns: it drifts too slowly to tell. */
    private var wholeSky = true
    private var width = 1280
    private var height = 800

    private var set = Stage.Set(-1, emptyList(), View.BLACK, emptyList(), 0, 0, 0f, false)

    /** The stage's own time in seconds, when the view came up on it, and the last frame's nanoseconds. */
    private var clock = 0.0
    private var shownAt = 0.0
    private var last = 0L
    private var frame = 0

    /** The time the frame clock reads, in seconds: what a [Pane.since] is told in. */
    private var wall = 0.0

    /** The star's own strength and the GPU's, eased, and how far the alarm has risen. */
    private var energy = 0f
    private var gpu = 0f
    private var alarm = 0f
    private var warm = 0f

    /** The Memory ocean's slop, how far the giant has turned, and each stream's particles' travel. */
    private var slop = 0f
    private var spin = 0f
    private val travelled = FloatArray(4)
    private val cores = FloatArray(64)
    private var coreCount = 1f

    private class Spun(var angle: Float = 0f, var speed: Float = 0f, var max: Float = 0f)

    private val rotors = HashMap<String, Spun>()

    /** The song's world: whose it is, how grown, how far turned, how lit. */
    private class Song(var seed: Float = 0f, var grow: Float = 0f, var spin: Float = 0f, var lit: Float = 0f) {
        val a = FloatArray(3) { .3f }
        val b = FloatArray(3) { .4f }
        val c = FloatArray(3) { .5f }
    }

    private val song = Song()

    /** What a figure shows, what it showed before it changed and when that was. */
    private class Written(var text: CharSequence = "", var before: CharSequence = "", var at: Double = -10.0, var read: Boolean = false)

    private val written = HashMap<Placed, Written>()
    private val clocks = HashMap<Face, Written>()

    /** A chart's points, rebuilt once a Snapshot. */
    private class Drawn(val traces: List<Trace>, val least: Trace?, val most: Trace?, var built: Int = -1, var anchor: Long = 0L)

    private val charts = HashMap<Placed, Drawn>()

    private class Meteor(val color: Color, val x: Float, val y: Float, val dx: Float, val dy: Float, val born: Double, val strength: Float)

    private class Ripple(val x: Float, val y: Float, val born: Double)

    /** A loop of plasma thrown up from the star's limb where a core's load leapt, [strength] by how far. */
    private class Flare(val angle: Float, val color: Color, val strength: Float, val lean: Float, val born: Double)

    private val flares = ArrayList<Flare>()

    /** Each core's load as it was a moment ago: it follows slowly, so a leap stands out from it. */
    private val settled = FloatArray(64) { 1f }

    private val meteors = ArrayList<Meteor>()
    private val ripples = ArrayList<Ripple>()
    private var nextMeteor = 0.0
    private var nextStray = 40.0
    private val random = Random(11L)

    private val stars = Array(190) { floatArrayOf(random.nextFloat() * WIDE, random.nextFloat() * HIGH, .35f + random.nextFloat() * random.nextFloat() * 1.1f, random.nextFloat(), .3f + random.nextFloat() * .9f) }

    /** Where words stand: no star or stream of bytes shines through them. */
    private var quiet = emptyList<Rect>()

    /** How far the stars have drifted, and how hard the ship's engines (the fans at Max) push, 0 to 1. */
    private var drift = 0.0
    private var thrust = 0f

    /** How far down the sky reaches in [view]. */
    private fun foot(view: View): Float = if (view == View.FULL) 350f else 560f

    override fun onSurfaceCreated(unused: GL10?, config: EGLConfig?) {
        square = Square()
        nebula = Program("nebula", TARGET_VERTEX, NEBULA)
        blend = Program("blend", TARGET_VERTEX, BLEND)
        ground = Program("ground", SCREEN_VERTEX, GROUND)
        waking = Program("waking", SCREEN_VERTEX, WAKING)
        down = Program("bloom down", TARGET_VERTEX, BLOOM_DOWN)
        up = Program("bloom up", TARGET_VERTEX, BLOOM_UP)
        corona = Program("corona", TARGET_VERTEX, CORONA)
        dial = Program("dial", TARGET_VERTEX, DIAL)
        eclipse = Program("eclipse", BODY_VERTEX, ECLIPSE)
        moon = Program("moon", BODY_VERTEX, MOON)
        giant = Program("giant", BODY_VERTEX, GIANT)
        ocean = Program("ocean", BODY_VERTEX, OCEAN)
        world = Program("world", BODY_VERTEX, WORLD)
        rotor = Program("rotor", BODY_VERTEX, ROTOR)
        limb = Program("limb", BODY_VERTEX, LIMB)
        boxes = Program("boxes", BOX_VERTEX, BOX)
        ribbons = Program("ribbons", RIBBON_VERTEX, RIBBON)
        glyphs = Program("glyphs", GLYPH_VERTEX, GLYPH)
        behind = Batch(intArrayOf(4, 4, 4, 4, 2), instanced = true)
        front = Batch(intArrayOf(4, 4, 4, 4, 2), instanced = true)
        strips = Batch(intArrayOf(2, 4, 2), instanced = false)
        letters = Batch(intArrayOf(4, 4, 4, 1), instanced = true)
        sky = Target(256, 160)
        glow = Target(320, 200)
        glowHalf = Target(160, 100)
        glowQuarter = Target(80, 50)
        glowBack = Target(160, 100)
        under = Target(320, 200, alpha = true)
        coronaLight = Target(ECLIPSE_WIDE / 2, ECLIPSE_WIDE / 2)
        dialFace = Target(ECLIPSE_WIDE, ECLIPSE_WIDE)
        dialled = Triple(0f, 0f, 0f)
        wholeSky = true
        noise = noiseTexture()
        map = newTexture(GLES30.GL_NEAREST, GLES30.GL_CLAMP_TO_EDGE)
        shade = newTexture(GLES30.GL_LINEAR, GLES30.GL_CLAMP_TO_EDGE)
        mapped = null
        last = 0L
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_DITHER)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
    }

    override fun onSurfaceChanged(unused: GL10?, width: Int, height: Int) {
        this.width = width
        this.height = height
        atlas = Atlas(resources, width / WIDE)
        written.clear()
        mapped = null
    }

    override fun onDrawFrame(unused: GL10?) {
        val now = System.nanoTime()
        // A long pause (the app in the background) does not fling anything.
        val seconds = if (last == 0L) 0f else ((now - last) / 1e9f).coerceIn(0f, .1f)
        last = now
        wall = now / 1e9
        stage.changed(set.version)?.let(::take)
        if (set.view != View.FULL && set.view != View.STANDBY) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glClearColor(0f, 0f, 0f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            synchronized(telemetry) { telemetry.step(seconds) }
            return
        }
        clock += seconds
        frame++
        synchronized(telemetry) {
            telemetry.step(seconds)
            gather(now, seconds)
        }
        paint()
        if (set.view == View.STANDBY) rest(now)
    }

    /** Standby mostly sits still, so it draws every other frame: past the first refresh since [start], and the swap waits for the second. */
    private fun rest(start: Long) {
        GLES30.glFlush()
        val left = STANDBY_MILLIS - (System.nanoTime() - start) / 1_000_000
        if (left > 0) Thread.sleep(left)
    }

    private fun take(next: Stage.Set) {
        if (next.view != set.view) {
            shownAt = clock
            energy = 0f
            wholeSky = true
        }
        set = next
        val here = next.nodes.toHashSet()
        written.keys.retainAll(here)
        charts.keys.retainAll(here)
        quiet = next.nodes.filter { it.node is Quiet }.map { it.at.inflate(4f) }
    }

    /** How far the view has lit up, 0 to 1. */
    private fun power(): Float = eased(((clock - shownAt) / IGNITION).toFloat())

    private fun eased(t: Float): Float = (1f - t.coerceIn(0f, 1f)).let { 1f - it * it * it }

    private fun breathe(period: Double, phase: Double = 0.0): Float = (.5 + .5 * sin((clock / period + phase) * 2 * PI)).toFloat()

    // Gathering a frame, under the Telemetry's lock.

    private fun gather(now: Long, seconds: Float) {
        behind.clear()
        front.clear()
        strips.clear()
        letters.clear()
        val power = power()
        val full = set.view == View.FULL
        energy += (telemetry.cpu.glide.value - energy) * min(1f, seconds * 1.6f)
        gpu += (telemetry.gpu.glide.value - gpu) * min(1f, seconds * 1.6f)
        alarm += ((if (set.alarm && full) 1f else 0f) - alarm) * min(1f, seconds * 2f)
        warm = if (full) warmth(set.hour) else 0f
        spin = (spin + seconds * (.012f + .10f * gpu)) % 1f
        slop = min(1f, slop * exp(-seconds / 1.8f) + abs(telemetry.ram.glide.velocity) * seconds * 9f)
        heavens(seconds, full)
        for (placed in set.nodes) {
            val at = placed.at
            when (val node = placed.node) {
                is Eclipse -> {
                    cpuLoad = node.load.value.coerceIn(0f, 1f)
                    cpuHeat = ((node.temperature.value - 30f) / 70f).coerceIn(0f, 1f)
                    gatherCores(node)
                    petals(node, at, power)
                    flares(node, at, seconds)
                }
                is Stream -> stream(node, seconds, power)
                is Aurora -> aurora(node, at)
                is Rotor -> turn(node, seconds)
                is World -> grow(node, seconds, now)
                is Bar -> bar(node, at, power)
                is Progress -> progress(node, at, now)
                is PageBar -> pageBar(node, at, now)
                is Pane -> pane(node, at)
                is Thumb -> thumb(node, at)
                is Beacon -> beacon(node, at)
                is Chart -> chart(placed, node, at, now, power)
                is Figure -> figure(placed, node, at)
                is Quiet -> Unit
                is Giant -> {
                    gpuLoad = node.load.value.coerceIn(0f, 1f)
                    gauge(at, node.load, node.tint, power)
                }
                is Ocean -> {
                    ramLevel = node.level.value.coerceIn(0f, 1f)
                    gauge(at, node.level, node.tint, power)
                }
            }
        }
        if (full) shield(power)
        behind.upload()
        front.upload()
        strips.upload()
        letters.upload()
        atlas.upload()
    }

    /** Adds a box to this batch, centred on ([cx], [cy]), [hx] by [hy] from there to its edges. [add] makes it light alone, which darkens nothing under it. */
    private fun Batch.box(
        cx: Float, cy: Float, hx: Float, hy: Float, radius: Float,
        from: Color, fromAlpha: Float, to: Color = from, toAlpha: Float = fromAlpha,
        stroke: Float = 0f, soft: Float = 0f, angle: Float = 0f, add: Float = 0f, glow: Float = 0f,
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
    }

    private fun Batch.dot(x: Float, y: Float, r: Float, color: Color, alpha: Float, glow: Float = 0f) = box(x, y, r, r, r, color, alpha, glow = glow)

    /** A soft point of light. */
    private fun Batch.spark(x: Float, y: Float, reach: Float, color: Color, alpha: Float, glow: Float = 0f) = box(x, y, .4f, .4f, .4f, color, alpha, soft = reach, add = 1f, glow = glow)

    /** The stars, the shooting stars and a touch's ripples. */
    private fun heavens(seconds: Float, full: Boolean) {
        val since = (clock - shownAt).toFloat()
        val foot = foot(set.view)
        thrust += ((if (set.nodes.any { (it.node as? Rotor)?.max == true }) 1f else 0f) - thrust) * min(1f, seconds * .9f)
        drift += seconds * (1.1 + 30 * thrust)
        for ((x0, y, size, phase, rate) in stars) {
            // The near ones, the larger, drift faster.
            val x = (((x0 - drift * size) % WIDE + WIDE) % WIDE).toFloat()
            val sy = y * foot / HIGH
            // At Max they stretch into streaks, longest where they are nearest.
            val streak = 9f * thrust * size * size
            if (quiet.any { x + streak > it.left && x - streak < it.right && sy > it.top && sy < it.bottom }) continue
            if (full) {
                val dx = x - STAR_X
                val dy = sy - starY
                // None before the eclipse, and each lights as the front passes it.
                val r = sqrt(dx * dx + dy * dy)
                if (r < 150f || r > since * FRONT) continue
            } else {
                if (sy > horizon(x) - 14f) continue
            }
            val twinkle = .5f + .5f * sin(clock * rate + phase * 40).toFloat()
            behind.box(
                x + set.shiftX, sy + set.shiftY, .4f + streak, .4f, .4f,
                if (phase > .7f) ICE else INK, (.22f + .55f * twinkle) * min(1f, size + .25f) * (1f - .55f * thrust), soft = (1.6f + size * 1.7f) * (1f - .4f * thrust), add = 1f, glow = if (size > 1f) .7f else 0f,
            )
        }
        while (true) {
            val light = stage.light(meteorToo = clock >= nextMeteor && since > IGNITION) ?: break
            if (light.meteor) {
                meteors += meteor(light.color, 1f)
                nextMeteor = clock + .7
            } else {
                ripples += Ripple(light.x, light.y, clock)
            }
        }
        // Now and then one that nobody sent, faint.
        if (clock > nextStray) {
            if (since > IGNITION) meteors += meteor(INK, .45f)
            nextStray = clock + 45 + random.nextFloat() * 90
        }
        meteors.removeAll { clock - it.born > METEOR_SECONDS }
        for (m in meteors) {
            val t = ((clock - m.born) / METEOR_SECONDS).toFloat()
            val gone = t * t * (3 - 2 * t) * .35f + t * .65f
            val x = m.x + m.dx * gone
            val y = m.y + m.dy * gone
            val length = sqrt(m.dx * m.dx + m.dy * m.dy)
            val tail = min(gone * length, 210f * (1f - .5f * t))
            val ux = m.dx / length
            val uy = m.dy / length
            val light = m.strength * min(1f, t * 8f) * (1f - t * t)
            behind.box(x - ux * tail / 2, y - uy * tail / 2, tail / 2, 1.1f, 1.1f, m.color, 0f, lerp(m.color, INK, .5f), light, angle = atan2(uy, ux), add = 1f, glow = 1.6f)
            behind.spark(x, y, 11f, lerp(m.color, INK, .6f), light, glow = 1.8f)
        }
        ripples.removeAll { clock - it.born > RIPPLE_SECONDS }
        for (r in ripples) {
            val t = ((clock - r.born) / RIPPLE_SECONDS).toFloat()
            val reach = 14f + 190f * eased(t)
            behind.box(r.x, r.y, reach, reach, reach, MINT, .30f * (1f - t) * (1f - t), stroke = 1.2f, soft = 16f, add = 1f, glow = .8f)
        }
    }

    private fun meteor(color: Color, strength: Float): Meteor {
        val right = random.nextBoolean()
        val x = if (right) 60f + random.nextFloat() * 420f else 800f + random.nextFloat() * 420f
        val y = 10f + random.nextFloat() * 90f
        val far = 380f + random.nextFloat() * 260f
        val fall = .28f + random.nextFloat() * .30f
        return Meteor(color, x, y, if (right) far else -far, far * fall, clock, strength)
    }

    /** What the bodies show, read under the Telemetry's lock for the painting after it. */
    private var cpuLoad = 0f
    private var cpuHeat = 0f
    private var ramLevel = 0f
    private var gpuLoad = 0f

    /** How far round the song's moon is, or below zero for none. */
    private var moonTurn = -1f

    /** The star's height on the screen, from where Compose put the eclipse. */
    private var starY = 168f

    private fun gatherCores(node: Eclipse) {
        val list = node.cores()
        val n = list.size.coerceIn(1, cores.size)
        coreCount = n.toFloat()
        // Past as many petals as the shader holds, each stands for the busiest of a few cores.
        for (i in 0 until n) {
            var most = 0f
            for (k in i * list.size / n until max(i * list.size / n + 1, (i + 1) * list.size / n)) most = max(most, list.getOrNull(k)?.value ?: 0f)
            cores[i] = most.coerceIn(0f, 1f)
        }
    }

    /** A petal for each core, as long as it is busy, and round them the total load with a diamond at its head. */
    private fun petals(node: Eclipse, at: Rect, power: Float) {
        starY = at.center.y
        val x = at.center.x
        val y = at.center.y
        val outer = min(at.width, at.height) / 2
        val ring = outer - 9f
        val near = node.disc + 12f
        val far = ring - 9f
        val n = coreCount.toInt()
        val half = min(3.1f, .27f * TAU * near / n)
        for (i in 0 until n) {
            val load = cores[i] * power
            val angle = (i + .5f) / n * TAU - TAU / 4
            val length = (far - near) * max(load, .02f)
            val middle = near + length / 2
            val color = loadColor(load)
            front.box(
                x + cos(angle) * middle, y + sin(angle) * middle, length / 2 + half, half, half,
                color, .35f + .45f * min(1f, load * 4f), lerp(color, INK, .22f), .45f + .55f * min(1f, load * 4f), angle = angle, glow = .25f + .08f * load,
            )
        }
        val load = node.load.value.coerceIn(0f, 1f) * power
        arc(x, y, ring, 0f, load, 3.2f, loadColor(load), .50f, 1f)
        val head = load * TAU - TAU / 4
        val hx = x + cos(head) * ring
        val hy = y + sin(head) * ring
        val color = loadColor(load)
        front.spark(hx, hy, 11f, color, .6f * power, glow = .8f)
        front.box(hx, hy, 5f, .35f, .35f, INK, .7f * power, soft = 13f, add = 1f, glow = .6f)
        front.box(hx, hy, .35f, 5f, .35f, INK, .7f * power, soft = 13f, add = 1f, glow = .6f)
        front.dot(hx, hy, 2.9f, INK, power, glow = 1.4f)
    }

    /** Throws up a loop of plasma wherever a core's load leaps, and draws those still in flight. */
    private fun flares(node: Eclipse, at: Rect, seconds: Float) {
        val n = coreCount.toInt()
        for (i in 0 until n) {
            val leap = cores[i] - settled[i]
            settled[i] += leap * min(1f, seconds * if (leap > 0f) .5f else 4f)
            if (leap > LEAP && flares.size < MOST_FLARES && clock - shownAt > IGNITION) {
                flares += Flare((i + .5f) / n * TAU - TAU / 4, loadColor(cores[i]), min(1f, leap * 1.3f), random.nextFloat() * 2 - 1, clock)
                settled[i] = cores[i]
            }
        }
        flares.removeAll { clock - it.born > FLARE_SECONDS }
        for (flare in flares) {
            val t = ((clock - flare.born) / FLARE_SECONDS).toFloat()
            val height = (34f + 44f * flare.strength) * eased(t * 1.6f)
            val foot = .10f + .13f * flare.strength
            val light = .7f * flare.strength * min(1f, t * 9f) * (1f - t) * (1f - t)
            // The loop rises, then breaks at its top and rains back down both its sides.
            for (k in 0 until FLARE_BEADS) {
                val along = (k + .5f) / FLARE_BEADS
                val rise = sin(along * PI).toFloat()
                if (rise > 1.35f - .75f * t) continue
                val angle = flare.angle + (along - .5f) * 2 * foot + flare.lean * .10f * rise
                val r = node.disc + height * rise
                val slope = angle + TAU / 4 - (cos(along * PI) * height / (node.disc * foot * 2) * 1.2f).toFloat().coerceIn(-1.45f, 1.45f)
                front.box(
                    at.center.x + cos(angle) * r, at.center.y + sin(angle) * r, 3.6f, .9f, .9f,
                    flare.color, light, lerp(flare.color, INK, .55f), light, soft = 3f, angle = slope, add = 1f, glow = .4f,
                )
            }
        }
    }

    /** The radius of a world's gauge, and of the world inside it. */
    private fun gaugeOf(at: Rect): Float = min(at.width, at.height) / 2 - 11f

    private fun worldOf(at: Rect): Float = gaugeOf(at) - 11f

    /** The 270 degree gauge round a world: its groove and ticks, the lit part, and the bright bead at its head. */
    private fun gauge(at: Rect, glide: Glide, tint: Color, power: Float) {
        val x = at.center.x
        val y = at.center.y
        val r = gaugeOf(at)
        val share = glide.value.coerceIn(0f, 1f) * power
        arc(x, y, r, .625f, .75f * power, 4f, SLATE, .13f, .13f)
        for (i in 0..10) {
            val angle = (.625f + .075f * i) * TAU - TAU / 4
            if (i > 10 * power) break
            front.box(x + cos(angle) * (r + 7.5f), y + sin(angle) * (r + 7.5f), 2f, .5f, 0f, SLATE, if (i <= share * 10) .75f else .32f, angle = angle)
        }
        arc(x, y, r, .625f, .75f * share, 4f, tint, .45f, 1f)
        val angle = (.625f + .75f * share) * TAU - TAU / 4
        val bx = x + cos(angle) * r
        val by = y + sin(angle) * r
        front.spark(bx, by, 13f, tint, .7f * power, glow = 1f)
        front.dot(bx, by, 3f, INK, power, glow = 1.2f)
    }

    /** An arc of light, [share] of a circle from [start] turns past twelve o'clock, its strength going from [from] to [to]. */
    private fun arc(x: Float, y: Float, r: Float, start: Float, share: Float, width: Float, color: Color, from: Float, to: Float) {
        if (share < .002f) return
        val steps = max(2, (share * 120).toInt())
        val half = width / 2 + .7f
        stripOpen = false
        for (i in 0..steps) {
            val angle = (start + share * i / steps) * TAU - TAU / 4
            val dx = cos(angle)
            val dy = sin(angle)
            val alpha = from + (to - from) * i / steps
            rung(x + dx * (r + half), y + dy * (r + half), alpha, x + dx * (r - half), y + dy * (r - half), alpha, color, 1f, half / 1.1f)
        }
    }

    /** The rim between the windshield and the console: a line that catches the star's light most right under it. */
    private fun shield(power: Float) {
        val y = 358.5f + set.shiftY
        val light = loadColor(energy)
        val reach = 616f * power
        front.box(STAR_X - reach / 2, y, reach / 2, .7f, .7f, SLATE, 0f, light, .55f, glow = .4f)
        front.box(STAR_X + reach / 2, y, reach / 2, .7f, .7f, light, .55f, SLATE, 0f, glow = .4f)
        front.box(STAR_X, y, 70f, .9f, .9f, light, .35f + .15f * energy, soft = 9f, add = 1f, glow = .4f)
    }

    /** A stream's particles along a curve between the screen's edge and the star. */
    private fun stream(node: Stream, seconds: Float, power: Float) {
        val full = flow(node.rate.value)
        val slot = (if (node.fromLeft) 0 else 2) + if (node.inward) 0 else 1
        travelled[slot] = (travelled[slot] + seconds * (.07f + .26f * full)) % 1f
        if (full <= 0f) return
        val side = if (node.fromLeft) -1f else 1f
        // In above, out below, both behind the worlds and clear of the panels' words.
        val lane = if (node.inward) -38f else 30f
        val x0 = STAR_X + side * 460f
        val x3 = STAR_X + side * 84f
        val count = (9 + 38 * full).toInt()
        for (i in 0 until count) {
            // A golden step, so however many there are they never bunch.
            val seed = (i * .618034f) % 1f
            val t = (seed + travelled[slot]) % 1f
            val u = if (node.inward) t else 1f - t
            val spread = ((i * .7548777f) % 1f - .5f) * 2f
            val y0 = starY + lane + spread * 30f
            val y3 = starY + lane * .55f + spread * 14f
            val v = 1f - u
            val x = v * v * v * x0 + 3 * v * v * u * (x0 - side * 150f) + 3 * v * u * u * (x3 + side * 130f) + u * u * u * x3
            val y = (v * v * v + 3 * v * v * u) * y0 + (3 * v * u * u + u * u * u) * y3
            val long = (4f + 10f * full) * (.6f + .8f * ((i * .53f) % 1f))
            if (quiet.any { x + long > it.left && x - long < it.right && y > it.top && y < it.bottom }) continue
            val dx = 3 * v * v * (-side * 150f) + 6 * v * u * (x3 + side * 130f - x0 + side * 150f) + 3 * u * u * (-side * 130f)
            val dy = 6 * v * u * (y3 - y0)
            val alpha = min(1f, min(t, 1f - t) * 7f) * (.28f + .6f * full) * power * (.55f + .45f * ((i * .37f) % 1f))
            behind.box(x, y, long, .55f + .25f * full, 1.2f, node.color, 0f, lerp(node.color, INK, .12f), alpha * .9f, angle = atan2(dy, dx) + if (node.inward) 0f else PI.toFloat(), add = 1f, glow = 1.1f)
        }
    }

    private fun aurora(node: Aurora, at: Rect) {
        for (spot in node.glow.spots()) {
            val cx = at.left + spot.x * at.width
            val cy = at.top + spot.y * at.height
            val color = Color(spot.color)
            val rx = spot.radius * at.width * .62f
            // Clipped to the pane by hand: a wide soft lens that ends inside it.
            behind.box(cx.coerceIn(at.left + 60f, at.right - 60f), at.center.y + (cy - at.center.y) * .25f, 30f, 4f, 4f, color, spot.alpha * .85f, soft = min(rx, at.height * .5f - 5f), add = 1f, glow = -1f)
        }
    }

    private fun turn(node: Rotor, seconds: Float) {
        val spun = rotors.getOrPut(node.fan) { Spun(speed = node.degreesPerSecond) }
        // A real fan needs a second or two to spin up or down.
        spun.speed += (node.degreesPerSecond - spun.speed) * (1f - exp(-seconds * 3.3f))
        spun.angle = (spun.angle + spun.speed / 360f * seconds) % 1f
        spun.max += ((if (node.max) 1f else 0f) - spun.max) * min(1f, seconds * 4f)
    }

    private fun grow(node: World, seconds: Float, now: Long) {
        moonTurn = if (node.playback.shown) node.playback.fraction(now) ?: ((clock / 24.0) % 1.0).toFloat() else -1f
        val spots = node.glow.spots()
        if (node.seed != song.seed) {
            // The last song's world shrinks away, then this one's grows in its place.
            song.grow -= seconds * 3.2f
            if (song.grow <= 0f) {
                song.seed = node.seed
                song.grow = 0f
            }
        } else {
            song.grow = min(1f, song.grow + seconds * 1.5f)
        }
        fun ease(to: FloatArray, color: Int) {
            for (k in 0..2) to[k] += (((color shr (16 - 8 * k)) and 0xFF) / 255f - to[k]) * min(1f, seconds * 4f)
        }
        // Without colours yet the world is a plain slate one.
        ease(song.a, spots.getOrNull(0)?.color ?: 0xFF4E6A78.toInt())
        ease(song.b, spots.getOrNull(1)?.color ?: 0xFF2B3B4C.toInt())
        ease(song.c, spots.getOrNull(2)?.color ?: 0xFF7FA6B4.toInt())
        val playing = node.playback.playing || !node.playback.shown
        song.spin = (song.spin + seconds * if (playing) .035f else 0f) % 1f
        song.lit += ((if (playing) 1f else .55f) - song.lit) * min(1f, seconds * 3f)
    }

    private fun bar(node: Bar, at: Rect, power: Float) {
        val h = at.height
        val r = h / 2
        if (node.groove) front.box(at.center.x, at.center.y, at.width / 2, r, r, SLATE, .11f)
        val level = (node.glide?.value ?: node.level).coerceIn(0f, 1f) * power
        val x0 = at.left + at.width * node.from * power
        val w = at.width * (level - node.from * power)
        if (w < .5f) return
        val long = max(w, h)
        front.box(x0 + long / 2, at.center.y, long / 2, r, r, node.color, .42f * node.alpha, node.color, node.alpha, glow = .55f)
        if (!node.head) return
        val speed = min(1f, abs(node.glide?.velocity ?: 0f) * 3f)
        val x = x0 + long - r
        front.dot(x, at.center.y, r * .62f, lerp(node.color, INK, .75f), .95f * node.alpha, glow = .8f + speed)
        front.spark(x, at.center.y, 9f + 8f * speed, node.color, (.35f + .4f * speed) * node.alpha)
    }

    private fun progress(node: Progress, at: Rect, now: Long) {
        val playback = node.playback
        val u = playback.unfold.value.coerceIn(0f, 1f)
        if (u <= 0f) return
        val dim = u * if (playback.playing) 1f else .42f + .16f * breathe(5.0)
        val y = at.center.y
        front.box(at.center.x, y, at.width / 2, 1.6f, 1.6f, SLATE, .16f * u)
        val fraction = playback.fraction(now)
        val spots = telemetry.glow.spots()
        val tint = if (spots.isEmpty()) MINT else lerp(Color(spots[0].color), INK, .35f)
        if (fraction == null) {
            // A live stream has no length: the groove is lit, and a gleam runs along it while it plays.
            front.box(at.center.x, y, at.width / 2, 1.6f, 1.6f, Color(0xFF5AD7FF), .28f * dim, glow = .4f)
            if (!playback.playing) return
            val x = at.left + 40f + ((clock / 7.0) % 1.0).toFloat() * (at.width - 80f)
            front.box(x - 18f, y, 18f, 1.6f, 1.6f, Color(0xFF5AD7FF), 0f, Color(0xFF5AD7FF), .9f * dim, glow = .8f)
            front.box(x + 18f, y, 18f, 1.6f, 1.6f, Color(0xFF5AD7FF), .9f * dim, Color(0xFF5AD7FF), 0f, glow = .8f)
            return
        }
        val x = at.left + at.width * fraction
        val w = max(3.2f, x - at.left)
        front.box(at.left + w / 2, y, w / 2, 1.6f, 1.6f, tint, .35f * dim, tint, .95f * dim, glow = .5f)
        front.spark(x, y, 11f + 2f * breathe(3.0), tint, .55f * dim)
        front.dot(x.coerceIn(at.left + 3f, at.right - 3f), y, 3f, INK, .95f * dim, glow = .8f)
    }

    private fun hostMillis(now: Long): Double? {
        val at = telemetry.heardAt ?: return null
        return at.toEpochMilli() + (now - telemetry.heardNanos) / 1e6
    }

    private fun pageBar(node: PageBar, at: Rect, now: Long) {
        front.box(at.center.x, at.center.y, at.width / 2, at.height / 2, at.height / 2, node.color, .18f)
        val millis = hostMillis(now) ?: return
        val w = at.width * ((millis / 1000.0) % node.seconds / node.seconds).toFloat()
        if (w > .5f) front.box(at.left + w / 2, at.center.y, w / 2, at.height / 2, at.height / 2, node.color, .75f, glow = .4f)
    }

    private fun pane(node: Pane, at: Rect) {
        val age = node.since?.let { (wall - it).toFloat() } ?: 99f
        val lift = .20f * (1f - (age / .8f).coerceIn(0f, 1f))
        val breath = if (node.breath > 0f) .60f + .40f * breathe(node.breath.toDouble()) else 1f
        val x = at.center.x
        val y = at.center.y
        val hx = at.width / 2 + node.outset
        val hy = at.height / 2
        if (node.halo > 0f) front.box(x, y, hx, hy, node.radius, node.edge, .55f * breath * node.edge.alpha, stroke = node.stroke, soft = node.halo, add = 1f, glow = -.8f)
        val fill = node.fill.alpha + if (node.since != null) lift else 0f
        if (fill > 0f) front.box(x, y, hx, hy, node.radius, node.fill.copy(alpha = 1f), fill, glow = if (node.edge.alpha > 0f) 0f else node.glow)
        if (node.edge.alpha > 0f) front.box(x, y, hx, hy, node.radius, node.edge.copy(alpha = 1f), node.edge.alpha * breath, stroke = node.stroke, glow = node.glow)
        if (node.sweep && age < .6f) {
            val sx = at.left + at.width * (age / .6f)
            front.box(sx, at.top + .5f, min(30f, hx), 1f, 1f, INK, .5f, soft = 8f, add = 1f, glow = 1f)
        }
    }

    private fun thumb(node: Thumb, at: Rect) {
        val x = at.left + at.width * node.level.coerceIn(0f, 1f)
        val y = at.center.y
        val breath = if (node.breath > 0f) .35f + .5f * breathe(node.breath.toDouble()) else 1f
        front.spark(x, y, 22f, node.color, .5f * breath)
        front.dot(x, y, 9f, Color(0xFF0A1220), 1f)
        front.box(x, y, 9f, 9f, 9f, node.color, breath, stroke = 2f, glow = .9f)
        front.dot(x, y, 3f, node.color, breath, glow = .8f)
    }

    private fun beacon(node: Beacon, at: Rect) {
        val x = at.center.x
        val y = at.center.y
        val r = at.width / 2
        for (k in 0..1) {
            val t = ((clock / 3.6 + k * .5) % 1.0).toFloat()
            front.box(x, y, 3f + (r - 3f) * t, 3f + (r - 3f) * t, r, node.color, .5f * (1f - t), stroke = 1f, glow = .5f)
        }
        front.spark(x, y, 12f, node.color, .5f + .3f * breathe(3.6))
        front.dot(x, y, 3.2f, node.color, .95f, glow = 1f)
    }

    // Charts.

    private fun chart(placed: Placed, node: Chart, at: Rect, now: Long, power: Float) {
        val seconds = HISTORY_WINDOW.seconds.toFloat()
        if (node.grid) {
            for (k in 0..3) front.box(at.center.x, at.top + at.height * k / 4, at.width / 2, .5f, 0f, SLATE, .055f)
            front.box(at.center.x, at.bottom, at.width / 2, .5f, 0f, SLATE, .20f)
            for (m in 1..4) front.box(at.left + at.width * m / 5, at.center.y, .5f, at.height / 2, 0f, SLATE, .045f)
        }
        val drawn = charts.getOrPut(placed) {
            Drawn(node.series.map { Trace(at.width, seconds) }, if (node.band != null) Trace(at.width, seconds, pitch = 4f) else null, if (node.band != null) Trace(at.width, seconds, pitch = 4f) else null)
        }
        val millis = hostMillis(now) ?: return
        if (drawn.built != telemetry.generation) {
            drawn.built = telemetry.generation
            for ((i, series) in node.series.withIndex()) drawn.traces[i].update(series.history)
            node.band?.invoke()?.let { spread(it, drawn.least!!, drawn.most!!) }
        }
        val floor = node.floor()
        val span = max(node.top() - floor, 1e-6f)
        fun y(value: Float) = at.bottom - at.height * ((value - floor) / span * power).coerceIn(0f, 1.03f)
        val most = drawn.most
        if (most != null && most.drawn) {
            val x0 = at.right - ((millis - most.anchor) * most.pxPerMs).toFloat()
            hazeOver(most, drawn.least!!, x0, at, node.bandColor, ::y)
        }
        for ((i, series) in node.series.withIndex()) {
            val trace = drawn.traces[i]
            if (!trace.drawn) continue
            val history = series.history
            val x0 = at.right - ((millis - trace.anchor) * trace.pxPerMs).toFloat()
            // The head walks from the trace's last sample to the newest over the gap, so nothing jumps.
            val walked = headMillis(trace.anchor, history.millisAt(history.size - 1), millis, telemetry.cadence)
            val headX = min(at.right, at.right - ((millis - walked) * trace.pxPerMs).toFloat())
            val headY = y(series.head.value)
            val headShows = !history.valueAt(history.size - 1).isNaN()
            if (node.fill) under(trace, x0, headX, headY, headShows, at, series.color, ::y)
            ribbon(trace, x0, headX, headY, headShows, at, series.color, node.width, ::y)
            if (node.dot && headShows) {
                val t = ((clock / 2.8) % 1.0).toFloat()
                if (t < .5f) front.box(headX, headY, 3f + 11f * t, 3f + 11f * t, 20f, series.color, .5f * (1f - t * 2), stroke = 1f)
                front.spark(headX, headY, 10f, series.color, .8f)
                front.dot(headX, headY, 2.2f, INK, .95f, glow = 1f)
            }
        }
    }

    /** The least and the most of [histories] at each sample, thinned to a few pixels apart. */
    private fun spread(histories: List<dev.cptdawn.cockpit.History>, least: Trace, most: Trace) {
        most.envelope(histories, largest = true)
        least.envelope(histories, largest = false)
    }

    /** How much of a chart's light shows at [x]: it fades in from the left, so nothing pops as it scrolls off. */
    private fun fadeAt(x: Float, at: Rect): Float = ((x - at.left) / 22f).coerceIn(0f, 1f)

    private fun vertex(x: Float, y: Float, color: Color, alpha: Float, edge: Float, sharp: Float) = strips.add { d, i ->
        d[i] = x
        d[i + 1] = y
        d[i + 2] = color.red * alpha
        d[i + 3] = color.green * alpha
        d[i + 4] = color.blue * alpha
        d[i + 5] = alpha
        d[i + 6] = edge
        d[i + 7] = sharp
    }

    private var stripOpen = false
    private var stripX = 0f
    private var stripY = 0f

    /** Two corners of the strip; a new strip starts from its first corner twice, so nothing joins it to the last. */
    private fun rung(x1: Float, y1: Float, a1: Float, x2: Float, y2: Float, a2: Float, color: Color, edge: Float, sharp: Float) {
        if (!stripOpen) {
            if (strips.count > 0) {
                vertex(stripX, stripY, color, 0f, 0f, 0f)
                vertex(x1, y1, color, 0f, 0f, 0f)
            }
            stripOpen = true
        }
        vertex(x1, y1, color, a1, -edge, sharp)
        vertex(x2, y2, color, a2, edge, sharp)
        stripX = x2
        stripY = y2
    }

    /** The light under a series, fading toward the floor. */
    private inline fun under(trace: Trace, x0: Float, headX: Float, headY: Float, head: Boolean, at: Rect, color: Color, y: (Float) -> Float) {
        stripOpen = false
        for (i in 0..trace.size) {
            val last = i == trace.size
            if (last && (!head || trace.size == 0 || trace.value[i - 1].isNaN())) break
            val v = if (last) 0f else trace.value[i]
            if (v.isNaN()) {
                stripOpen = false
                continue
            }
            val x = if (last) headX else x0 + trace.x[i]
            if (x < at.left) continue
            val py = if (last) headY else y(v)
            rung(x, py, .30f * fadeAt(x, at), x, at.bottom, 0f, color, 0f, 99f)
        }
    }

    /** The haze between the least and the most of a chart's band. */
    private inline fun hazeOver(most: Trace, least: Trace, x0: Float, at: Rect, color: Color, y: (Float) -> Float) {
        stripOpen = false
        for (i in 0 until min(most.size, least.size)) {
            val x = x0 + most.x[i]
            if (x < at.left) continue
            if (most.value[i].isNaN()) {
                stripOpen = false
                continue
            }
            val a = color.alpha * fadeAt(x, at)
            rung(x, y(most.value[i]), a, x, y(least.value[i]), a * .25f, color, 0f, 99f)
        }
    }

    private val px = FloatArray(1_024)
    private val py = FloatArray(1_024)

    /** A series as a ribbon of light, its joints mitred. */
    private inline fun ribbon(trace: Trace, x0: Float, headX: Float, headY: Float, head: Boolean, at: Rect, color: Color, width: Float, y: (Float) -> Float) {
        var n = 0
        for (i in 0..trace.size) {
            val end = i == trace.size
            val gap = !end && trace.value[i].isNaN()
            if (end && head && n > 0) {
                px[n] = headX
                py[n++] = headY
            }
            if (!end && !gap) {
                val x = x0 + trace.x[i]
                if (x >= at.left && n < px.size - 1) {
                    px[n] = x
                    py[n++] = y(trace.value[i])
                }
            }
            if ((gap || end) && n > 0) {
                strip(n, at, color, width)
                n = 0
            }
        }
    }

    private fun strip(n: Int, at: Rect, color: Color, width: Float) {
        if (n < 2) return
        stripOpen = false
        // Half a pixel past its width on either side, for the feather.
        val half = width / 2 + .7f
        for (i in 0 until n) {
            val a = max(0, i - 1)
            val b = min(n - 1, i + 1)
            var tx = px[b] - px[a]
            var ty = py[b] - py[a]
            val length = max(1e-3f, sqrt(tx * tx + ty * ty))
            tx /= length
            ty /= length
            // Across a sharp peak the averaged normal thins the line: widen it back, up to twice.
            val sx = px[b] - px[i]
            val sy = py[b] - py[i]
            val sl = max(1e-3f, sqrt(sx * sx + sy * sy))
            val miter = if (i == 0 || i == n - 1) 1f else min(2f, 1f / max(.5f, abs((sx * tx + sy * ty) / sl)))
            val nx = -ty * half * miter
            val ny = tx * half * miter
            val alpha = fadeAt(px[i], at)
            rung(px[i] + nx, py[i] + ny, alpha, px[i] - nx, py[i] - ny, alpha, color, 1f, half / 1.1f)
        }
    }

    // Figures.

    private fun figure(placed: Placed, node: Figure, at: Rect) {
        // A clock keeps its roll however its node is made anew each minute.
        val shown = if (node.roll) clocks.getOrPut(node.face) { Written() } else written.getOrPut(placed) { Written() }
        // Twenty times a second is as fast as anyone reads a counting number, and writing one is not free here.
        val moving = node.moving()
        if (moving) shown.read = false
        if (if (moving) node.roll || frame % 3 == 0 || shown.text.isEmpty() else !shown.read) {
            val text = node.text()
            if (text.toString() != shown.text.toString()) {
                shown.before = if (shown.text.isEmpty()) text else shown.text
                shown.text = text
                shown.at = clock
            }
            // Once it comes to rest it is read once more, so it always ends on the reading itself.
            if (!moving) shown.read = true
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
        val base = snapped(at.top + node.baseline, this.width / WIDE)
        for (i in 0 until end) {
            val c = text[i]
            val old = shown.before.getOrNull(i)
            val rolled = if (!node.roll || old == null || old == c) 1f else eased(((clock - shown.at - (end - 1 - i) * .05) / .7).toFloat())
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

    private fun letter(face: Face, c: Char, x: Float, base: Float, cell: Float, color: Color, alpha: Float, glow: Float) {
        if (c == ' ' || alpha <= .004f) return
        val glyph = atlas.glyph(face, c)
        val scale = width / WIDE
        letters.add { d, i ->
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

    // Painting a frame.

    private fun paint() {
        val power = power()
        val since = (clock - shownAt).toFloat()
        val full = set.view == View.FULL
        val sun = sun(set.hour)
        // Counted from when the view came up, so a float keeps it fine; it starts over, with a jump, only after eight hours in one view.
        val t = ((clock - shownAt) % 28_800.0).toFloat()
        if (set.panes != mapped) {
            fillMap(map, shade, width, height, set.panes)
            mapped = set.panes
        }
        val light = loadColor(energy)
        val shine = if (full) (.40f + .75f * energy) * power else .12f

        GLES30.glDisable(GLES30.GL_BLEND)
        nebula(power, t, sun)
        for (placed in set.nodes) if (placed.node is Eclipse) corona(placed.node, placed.at, power, t)

        // Everything that glows, small, then blurred down and back up its ladder.
        glow.begin()
        GLES30.glEnable(GLES30.GL_BLEND)
        scene(pass = 1f, power, since, t, sun)
        GLES30.glDisable(GLES30.GL_BLEND)
        step(glow, glowHalf)
        step(glowHalf, glowQuarter)
        climb(glowQuarter, glowHalf, glowBack, wide = .95f, keep = .75f)

        // The light's front, running out from the star as the view comes up.
        val wave = if (since * FRONT > 2_400f) 99_999f else since * FRONT
        val heart = if (full) starY else 420f
        under.begin()
        blend.use()
        blend.texture("u_nebula", 0, sky.texture)
        blend.texture("u_glow", 1, glowBack.texture)
        blend.texture("u_shade", 2, shade)
        blend.texture("u_near", 3, glow.texture)
        blend.set("u_shift", set.shiftX / WIDE, set.shiftY / HIGH)
        blend.set("u_star", STAR_X, heart)
        blend.set("u_light", light.red * shine, light.green * shine, light.blue * shine)
        blend.set("u_wave", wave)
        square.draw()

        // The screen.
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        val base = if (wave > 9_999f) ground else waking
        base.use()
        base.texture("u_under", 0, under.texture)
        base.texture("u_map", 1, map)
        base.set("u_shift", set.shiftX / WIDE, set.shiftY / HIGH)
        // The alpha it is multiplied by was stored at three fifths.
        base.set("u_light", light.red * shine / .6f, light.green * shine / .6f, light.blue * shine / .6f)
        if (base === waking) {
            base.set("u_star", STAR_X, heart)
            base.set("u_wave", wave)
        }
        square.draw()
        GLES30.glEnable(GLES30.GL_BLEND)
        scene(pass = 0f, power, since, t, sun)
    }

    /** Draws the nebula small: all of it as a view comes up, then one half of it a frame. */
    private fun nebula(power: Float, t: Float, sun: Sun) {
        sky.resume()
        if (!wholeSky) {
            GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
            GLES30.glScissor(0, if (frame % 2 == 0) 0 else sky.height / 2, sky.width, sky.height / 2)
        }
        nebula.use()
        nebula.texture("u_noise", 0, noise)
        nebula.set("u_t", t)
        nebula.set("u_energy", energy)
        nebula.set("u_gpu", gpu)
        nebula.set("u_warm", warm)
        nebula.set("u_alert", if (alarm < .01f) 0f else alarm * edgeGlow(clock) * 1.5f)
        nebula.set("u_standby", if (set.view == View.FULL) 0f else 1f)
        nebula.set("u_power", power)
        nebula.set("u_star", STAR_X, starY)
        nebula.set("u_sun", sun.x, horizon(sun.x) - sun.height, sun.height)
        nebula.set("u_core", cores)
        nebula.set("u_n", coreCount)
        square.draw()
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        wholeSky = false
    }

    /** Draws the corona at half size, and the dial once for each size it has. */
    private fun corona(node: Eclipse, at: Rect, power: Float, t: Float) {
        val outer = min(at.width, at.height) / 2
        val shape = Triple(node.disc, outer, coreCount)
        if (shape != dialled) {
            dialFace.begin()
            dial.use()
            dial.set("u_disc", node.disc)
            dial.set("u_outer", outer)
            dial.set("u_n", coreCount)
            dial.set("u_wide", ECLIPSE_WIDE.toFloat())
            square.draw()
            dialled = shape
        }
        coronaLight.begin()
        corona.use()
        corona.texture("u_noise", 0, noise)
        corona.set("u_t", t)
        corona.set("u_load", cpuLoad * power)
        corona.set("u_disc", node.disc)
        corona.set("u_outer", outer)
        corona.set("u_power", power)
        corona.set("u_breath", .82f + .18f * breathe(6.0))
        corona.set("u_wide", ECLIPSE_WIDE.toFloat())
        corona.set("u_core", cores)
        corona.set("u_n", coreCount)
        square.draw()
    }

    /** The height of Standby's horizon at [x]. */
    private fun horizon(x: Float): Float = 1880f - sqrt(1480f * 1480f - (x - 640f) * (x - 640f))

    private fun step(from: Target, to: Target) {
        to.begin()
        down.use()
        down.texture("u_from", 0, from.texture)
        down.set("u_texel", 1f / from.width, 1f / from.height)
        square.draw()
    }

    private fun climb(from: Target, own: Target, to: Target, wide: Float, keep: Float) {
        to.begin()
        up.use()
        up.texture("u_from", 0, from.texture)
        up.texture("u_own", 1, own.texture)
        up.set("u_texel", .5f / from.width, .5f / from.height)
        up.set("u_wide", wide)
        up.set("u_keep", keep)
        square.draw()
    }

    /** Sets [program] up to draw a body centred on ([x], [y]), [wide] by [high]. */
    private fun body(program: Program, x: Float, y: Float, wide: Float, high: Float, pass: Float) {
        program.use()
        program.texture("u_noise", 0, noise)
        program.set("u_rect", x, y, wide, high)
        program.set("u_flip", if (pass > 0f) -1f else 1f)
        program.set("u_pass", pass)
    }

    private fun scene(pass: Float, power: Float, since: Float, t: Float, sun: Sun) {
        if (set.view == View.STANDBY) {
            body(limb, 640f, 600f, WIDE, 520f, pass)
            limb.set("u_t", t)
            limb.set("u_sun", sun.x, horizon(sun.x) - sun.height, sun.height)
            limb.set("u_day", sun.day)
            square.draw()
        }
        draw(boxes, behind, pass)
        for (placed in set.nodes) {
            val at = placed.at
            when (val node = placed.node) {
                is Ocean -> {
                    val r = worldOf(at)
                    body(ocean, at.center.x, at.center.y, r * 2 + 4f, r * 2 + 4f, pass)
                    ocean.set("u_R", r)
                    ocean.set("u_t", t)
                    ocean.set("u_level", ramLevel * power)
                    ocean.set("u_slop", max(slop, 1f - power))
                    ocean.set("u_star", energy)
                    ocean.set("u_power", min(1f, since * 1.6f))
                    ocean.set("u_tint", node.tint.red, node.tint.green, node.tint.blue)
                    square.draw()
                }
                is Giant -> {
                    val r = worldOf(at)
                    // As wide as the rings, and as high as they stand on their tilt.
                    body(giant, at.center.x, at.center.y, r * 3.36f, r * 2 + 4f, pass)
                    giant.set("u_R", r)
                    giant.set("u_spin", spin)
                    giant.set("u_load", gpuLoad * power)
                    giant.set("u_star", energy)
                    giant.set("u_power", min(1f, since * 1.6f))
                    square.draw()
                }
                is Eclipse -> {
                    // On whole pixels, so the dial's lines stay as fine as they were drawn.
                    val x = floor(at.center.x)
                    val y = floor(at.center.y)
                    body(eclipse, x, y, ECLIPSE_WIDE.toFloat(), ECLIPSE_WIDE.toFloat(), pass)
                    eclipse.texture("u_corona", 0, coronaLight.texture)
                    eclipse.texture("u_dial", 1, dialFace.texture)
                    eclipse.set("u_wide", ECLIPSE_WIDE.toFloat())
                    // Less of a busy star goes into the bloom, or its glow would wash its own colour out.
                    eclipse.set("u_light", if (pass > 0f) .75f - .60f * energy else 1f - .38f * energy)
                    eclipse.set("u_dialled", if (pass > 0f) 0f else power)
                    square.draw()
                    body(moon, x, y, node.disc * 2 + 8f, node.disc * 2 + 8f, pass)
                    moon.set("u_t", t)
                    moon.set("u_load", cpuLoad * power)
                    moon.set("u_temp", cpuHeat)
                    moon.set("u_heat", node.heat.red, node.heat.green, node.heat.blue)
                    moon.set("u_disc", node.disc)
                    moon.set("u_power", power)
                    square.draw()
                }
                is World -> {
                    body(world, at.center.x, at.center.y, at.width, at.height, pass)
                    world.set("u_R", min(at.width, at.height) / 2 - 14f)
                    world.set("u_spin", song.spin)
                    world.set("u_seed", song.seed)
                    world.set("u_lit", song.lit * if (pass > 0f) .45f else 1f)
                    world.set("u_grow", eased(song.grow))
                    world.set("u_moon", moonTurn)
                    world.set("u_a", song.a[0], song.a[1], song.a[2])
                    world.set("u_b", song.b[0], song.b[1], song.b[2])
                    world.set("u_c", song.c[0], song.c[1], song.c[2])
                    square.draw()
                }
                is Rotor -> {
                    val spun = rotors[node.fan] ?: continue
                    body(rotor, at.center.x, at.center.y, at.width + 12f, at.height + 12f, pass)
                    rotor.set("u_R", at.width / 2)
                    rotor.set("u_angle", spun.angle)
                    // The share of a turn it makes in a frame smears its blades that far.
                    rotor.set("u_blur", spun.speed / 360f / 60f * 1.6f)
                    rotor.set("u_max", spun.max)
                    rotor.set("u_tint", node.tint.red, node.tint.green, node.tint.blue)
                    square.draw()
                }
                else -> Unit
            }
        }
        draw(ribbons, strips, pass)
        draw(boxes, front, pass)
        if (letters.count > 0) {
            glyphs.use()
            glyphs.texture("u_atlas", 0, atlas.texture)
            draw(glyphs, letters, pass)
        }
    }

    private fun draw(program: Program, batch: Batch, pass: Float) {
        if (batch.count == 0) return
        program.use()
        program.set("u_flip", if (pass > 0f) -1f else 1f)
        program.set("u_pass", pass)
        batch.draw()
    }

    private companion object {
        /** How long a shooting star and a touch's ripple last. */
        const val METEOR_SECONDS = 1.35
        const val RIPPLE_SECONDS = 1.1

        /** How far a core's load must leap to throw a flare, how long one lasts, how many fly at once and of how many beads each is. */
        const val LEAP = .45f
        const val FLARE_SECONDS = 2.4
        const val MOST_FLARES = 3
        const val FLARE_BEADS = 26

        /** One and a half refreshes: the middle of the second. */
        const val STANDBY_MILLIS = 25L
    }
}
