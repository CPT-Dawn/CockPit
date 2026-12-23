package dev.cptdawn.cockpit.stage

import android.content.res.Resources
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.os.Process
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import dev.cptdawn.cockpit.Telemetry
import dev.cptdawn.cockpit.View
import dev.cptdawn.cockpit.panel.edgeGlow
import dev.cptdawn.cockpit.panel.loadColor
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.floor
import kotlin.math.min

/** The target of the colour of the gas's light over the windshield: one texel for each of the gas's cells. */
private const val DYE_WIDE = 320
private const val DYE_HIGH = 200

/** The square the corona and its dial are drawn in. */
private const val ECLIPSE_WIDE = 320

/**
 * Draws the stage, on the surface's own thread and at its own pace: it alone steps the Telemetry,
 * so a Snapshot that keeps the UI thread busy never holds up a needle. Each frame it has every part
 * of the picture gather what it shows, then paints it: it draws the nebula small, the colour of the
 * gas's light over the windshield small, everything that glows small and blurs that into the bloom, then the
 * ground (nebula, glass, bloom and the gas's light in one pass)
 * and over it the worlds, the charts, the bars and the figures.
 */
internal class Renderer(private val stage: Stage, private val telemetry: Telemetry, private val resources: Resources) : GLSurfaceView.Renderer, AutoCloseable {
    private lateinit var square: Square
    private lateinit var nebula: Program
    private lateinit var dye: Program
    private lateinit var blend: Program
    private lateinit var ground: Program
    private lateinit var openGround: Program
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
    private lateinit var luna: Program
    private lateinit var boxes: Program
    private lateinit var ribbons: Program
    private lateinit var glyphs: Program

    private lateinit var sky: Target
    private lateinit var glow: Target
    private lateinit var glowHalf: Target
    private lateinit var glowQuarter: Target
    private lateinit var glowBack: Target
    private lateinit var dyed: Target
    private lateinit var under: Target
    private lateinit var coronaLight: Target
    private lateinit var dialFace: Target

    private var noise = 0
    private lateinit var glass: Glass

    /** The disc, the rim and the count of cores the dial was drawn for. */
    private var dialled = Triple(0f, 0f, 0f)

    /** Whether the nebula and the corona are both drawn this frame; else one of the two, by turns: they drift too slowly to tell. */
    private var wholeSky = true

    /** This context's atlas, given back when a new size needs another. */
    private var atlas: Atlas? = null
    private var width = 1280
    private var height = 800

    /** When the nebula was last made, by the frame's clock. */
    private var skyAt = 0.0

    /** The state of the gas that [dyed] shows. */
    private var dyedOf = -1L

    /** How many rows of [dyed] the windshield takes: down to just under the top of the glass, or where no glass stands, as far as the gas has fine light. */
    private var sill = 0

    /** Whether a pane hides where the windshield ends. Where none does, its light fades into the one below. */
    private var sillHidden = false

    /** The view the motes' shade was last made for. */
    private var shaded: View? = null

    /** How far the alarm has risen, when nothing was last wrong, and how warm the hour makes the sky. */
    private var alarm = 0f
    private var alarmAt = 0.0
    private var warm = 0f

    private val gas = GasEngine()
    private lateinit var motes: Motes

    /** What the parts share, then the parts themselves: each knows only the ones above it. */
    private val frame = Frame(telemetry)
    private val strip = Strip(frame)
    private val music = Music(frame, stage)
    private val worlds = Worlds(frame, music, strip)
    private val windshield = Windshield(frame, stage, gas, music, worlds)
    private val weather = Weather(frame, stage, gas, music, worlds, windshield)
    private val dance = Dance(frame, music, worlds, weather.sea) { gas.tell(it) }
    private val figures = Figures(frame)
    private val night = Night(frame, figures, resources)
    private val charts = Charts(frame, strip)
    private val console = Console(frame)

    override fun onSurfaceCreated(unused: GL10?, config: EGLConfig?) {
        // The gas works on all four cores, and the picture must not wait for one.
        Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
        square = Square()
        nebula = Program("nebula", TARGET_VERTEX, NEBULA)
        dye = Program("dye", BENT_VERTEX, DYE)
        blend = Program("blend", BENT_VERTEX, BLEND)
        ground = Program("ground", SCREEN_VERTEX, GROUND)
        openGround = Program("open ground", BENT_SCREEN_VERTEX, OPEN_GROUND)
        waking = Program("waking", BENT_SCREEN_VERTEX, WAKING)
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
        luna = Program("luna", BODY_VERTEX, LUNA)
        boxes = Program("boxes", BOX_VERTEX, BOX)
        ribbons = Program("ribbons", RIBBON_VERTEX, RIBBON)
        glyphs = Program("glyphs", GLYPH_VERTEX, GLYPH)
        frame.behind = Batch(intArrayOf(4, 4, 4, 4, 2, 4), instanced = true)
        frame.front = Batch(intArrayOf(4, 4, 4, 4, 2, 4), instanced = true)
        frame.strips = Batch(intArrayOf(2, 4, 2), instanced = false)
        frame.letters = Batch(intArrayOf(4, 4, 4, 1), instanced = true)
        sky = Target(224, 140)
        glow = Target(320, 200)
        glowHalf = Target(160, 100)
        glowQuarter = Target(80, 50)
        glowBack = Target(160, 100)
        dyed = Target(DYE_WIDE, DYE_HIGH, alpha = true)
        under = Target(320, 200, alpha = true)
        coronaLight = Target(ECLIPSE_WIDE / 2, ECLIPSE_WIDE / 2)
        dialFace = Target(ECLIPSE_WIDE, ECLIPSE_WIDE)
        dialled = Triple(0f, 0f, 0f)
        wholeSky = true
        noise = noiseTexture()
        gas.open()
        motes = Motes(gas)
        glass = Glass(newTexture(GLES30.GL_NEAREST, GLES30.GL_CLAMP_TO_EDGE), newTexture(GLES30.GL_LINEAR, GLES30.GL_CLAMP_TO_EDGE))
        // The old context took its atlas with it.
        atlas = null
        frame.restart()
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_DITHER)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
    }

    override fun onSurfaceChanged(unused: GL10?, width: Int, height: Int) {
        this.width = width
        this.height = height
        frame.scale = width / WIDE
        atlas?.free()
        atlas = Atlas(resources, frame.scale).also { frame.atlas = it }
        figures.clear()
        glass.forget()
    }

    /** Ends the gas's own thread. Nothing is drawn after this. */
    override fun close() = gas.close()

    override fun onDrawFrame(unused: GL10?) {
        val now = System.nanoTime()
        frame.begin(now)
        stage.changed(frame.set.version)?.let(::take)
        if (frame.set.view != View.FULL && frame.set.view != View.STANDBY) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glClearColor(0f, 0f, 0f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            synchronized(telemetry) { telemetry.step(frame.seconds) }
            return
        }
        frame.advance()
        synchronized(telemetry) {
            telemetry.step(frame.seconds)
            gather()
        }
        paint()
        if (slow) rest(now)
    }

    /** Whether every other frame is enough: Standby mostly sits still, and a low battery must gain on its cable. */
    private val slow: Boolean get() = frame.set.view == View.STANDBY || stage.saving

    /** Sits out every other frame: past the first refresh since [start], and the swap waits for the second. */
    private fun rest(start: Long) {
        GLES30.glFlush()
        val left = REST_MILLIS - (System.nanoTime() - start) / 1_000_000
        if (left > 0) Thread.sleep(left)
    }

    private fun take(next: Stage.Set) {
        if (next.view != frame.set.view) {
            wholeSky = true
            windshield.letGo()
        }
        frame.take(next)
        val here = next.nodes.toHashSet()
        figures.keep(here)
        charts.keep(here)
        val words = next.nodes.filter { it.node is Quiet }.map { it.at }
        if (words != frame.hush.words || next.view != shaded) {
            frame.hush.keep(words)
            shaded = next.view
            // The motes keep off the words too, and off the glass; Standby's real sky has none.
            val light = frame.hush.lightPercent.copyOf()
            val full = next.view == View.FULL
            gas.tell {
                shade(light, Hush.HUSH_WIDE, Hush.HUSH_HIGH, Hush.HUSH_CELL, MOTES_FLOOR)
                wander(if (full) WANDERING else 0)
            }
        }
    }

    // Gathering a frame, under the Telemetry's lock.

    private fun gather() {
        frame.behind.clear()
        frame.front.clear()
        frame.strips.clear()
        frame.letters.clear()
        val full = frame.full
        worlds.follow()
        if (!frame.set.alarm) alarmAt = frame.clock
        // It rises at once, and after a while sinks to a reminder: what is wrong stays lit on its own pane.
        val fresh = frame.clock - alarmAt < ALARM_SECONDS
        alarm += ((if (!frame.set.alarm || !full) 0f else if (fresh) 1f else .32f) - alarm) * min(1f, frame.seconds * if (fresh) 2f else .4f)
        warm = if (full) warmth(frame.set.hour) else 0f
        music.listen()
        weather.rock()
        windshield.strike()
        windshield.engines()
        if (full) windshield.flight() else frame.hostMillis()?.let { night.sky(it) }
        windshield.lights()
        for (placed in frame.set.nodes) {
            val at = placed.at
            when (val node = placed.node) {
                is Eclipse -> {
                    worlds.eclipse(node, at)
                    windshield.flares(node, at)
                }
                is Stream -> windshield.stream(node)
                is Aurora -> console.aurora(node, at)
                is Rotor -> worlds.turn(node)
                is World -> worlds.world(node, at)
                is Bar -> console.bar(node, at)
                is Progress -> console.progress(node, at)
                is PageBar -> console.pageBar(node, at)
                is Pane -> console.pane(node, at)
                is Thumb -> console.thumb(node, at)
                is Beacon -> console.beacon(node, at)
                is Chart -> charts.chart(placed, node, at)
                is Figure -> figures.figure(placed, node, at)
                is Quiet -> Unit
                is Giant -> worlds.giant(node, at)
                is Ocean -> worlds.ocean(node, at, weather.sea)
            }
        }
        if (full) {
            windshield.shield()
            windshield.hold()
        } else {
            night.comet(sun(frame.set.hour), windshield.struckAt)
        }
        dance.move()
        weather.stir()
        frame.behind.upload()
        frame.front.upload()
        frame.strips.upload()
        frame.letters.upload()
        frame.atlas.upload()
    }

    // Painting a frame.

    private fun paint() {
        val power = frame.power
        val since = frame.since
        val full = frame.full
        val sun = sun(frame.set.hour)
        // Counted from when the view came up, so a float keeps it fine; it starts over, with a jump, only after eight hours in one view.
        val t = ((frame.clock - frame.shownAt) % 28_800.0).toFloat()
        glass.keep(width, height, frame.set.panes, if (full) frame.hush.words else emptyList())
        val glassTop = if (full) frame.set.panes.minOfOrNull { sillOver(it) } else null
        sill = glassTop ?: (DYE_HIGH / 2)
        sillHidden = glassTop != null
        val light = loadColor(frame.energy)
        val shine = if (full) (.40f + .75f * frame.energy) * power else .12f

        GLES30.glDisable(GLES30.GL_BLEND)
        // What drifts slowly or is all blur is drawn every other frame, by turns, so no frame has it all to do.
        val even = wholeSky || !full || frame.count % 2 == 0
        val odd = wholeSky || frame.count % 2 == 1
        // The nebula is made anew only every fourth frame, and glides along with the gas meanwhile.
        if (wholeSky || !full || frame.count % 4 == 0) nebula(power, t, sun)
        if (odd) for (placed in frame.set.nodes) if (placed.node is Eclipse) corona(placed.node, placed.at, power, t)
        if (wholeSky || dyedOf != gas.state) dye()
        wholeSky = false

        // Everything that glows, small, then blurred down and back up its ladder.
        glow.begin()
        GLES30.glEnable(GLES30.GL_BLEND)
        scene(pass = 1f, power, since, t, sun)
        GLES30.glDisable(GLES30.GL_BLEND)
        if (even) {
            step(glow, glowHalf)
            step(glowHalf, glowQuarter)
            climb(glowQuarter, glowHalf, glowBack, wide = .95f, keep = .75f)
        }

        // The light's front, running out from the star as the view comes up.
        val wave = if (since * FRONT > 2_400f) 99_999f else since * FRONT
        // Each hour another front runs out, slower and over the glass that already stands.
        val hourly = ((frame.clock - windshield.struckAt) * FRONT * .6f).toFloat()
        under.begin()
        blend.use()
        blend.texture("u_nebula", 0, sky.texture)
        blend.texture("u_glow", 1, glowBack.texture)
        blend.texture("u_shade", 2, glass.shade)
        blend.texture("u_near", 3, glow.texture)
        gas.ink(blend, 4)
        val end = sill / DYE_HIGH.toFloat()
        blend.set("u_fade", end - if (sillHidden) .0001f else SILL_FADE, end)
        blend.set("u_shift", frame.set.shiftX / WIDE, frame.set.shiftY / HIGH)
        blend.set("u_light", light.red * shine, light.green * shine, light.blue * shine)
        blend.set("u_wave", if (wave > 9_999f && full && hourly < 1_600f) hourly else wave)
        bent(blend)

        // The screen.
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        val rows = height * sill / DYE_HIGH
        if (wave > 9_999f) {
            GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
            GLES30.glScissor(0, height - rows, width, rows)
            ground(openGround, light, shine, wave)
            GLES30.glScissor(0, 0, width, height - rows)
            ground(ground, light, shine, wave)
            GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        } else {
            ground(waking, light, shine, wave)
        }
        GLES30.glEnable(GLES30.GL_BLEND)
        scene(pass = 0f, power, since, t, sun)
    }

    /** The row of [dyed] just under the top edge of the glass [pane], where the pane hides the seam. It is even, so it falls between two rows of [under] too. */
    private fun sillOver(pane: Rect): Int = (((pane.top + frame.set.shiftY + 8f) / HIGH * DYE_HIGH / 2).toInt() * 2).coerceIn(0, DYE_HIGH)

    /** Lays the ground [base] on the screen: the star's [light] at its [shine], and the front that has come [wave] far. */
    private fun ground(base: Program, light: Color, shine: Float, wave: Float) {
        base.use()
        base.texture("u_under", 0, under.texture)
        base.texture("u_map", 1, glass.texture)
        base.texture("u_dye", 2, dyed.texture)
        base.set("u_shift", frame.set.shiftX / WIDE, frame.set.shiftY / HIGH)
        // The alpha it is multiplied by was stored at three fifths.
        base.set("u_light", light.red * shine / .6f, light.green * shine / .6f, light.blue * shine / .6f)
        if (base === waking) {
            base.set("u_wave", wave)
        }
        if (base === ground) {
            square.draw()
        } else {
            gas.folds(base, 3)
            bent(base)
        }
    }

    private fun nebula(power: Float, t: Float, sun: Sun) {
        sky.begin()
        skyAt = frame.clock
        nebula.use()
        nebula.texture("u_noise", 0, noise)
        gas.drift(nebula, 1)
        nebula.set("u_t", t)
        nebula.set("u_energy", frame.energy)
        nebula.set("u_gpu", worlds.gpu)
        nebula.set("u_warm", warm)
        nebula.set("u_alert", if (alarm < .01f) 0f else alarm * edgeGlow(frame.clock) * 1.5f)
        nebula.set("u_standby", if (frame.full) 0f else 1f)
        nebula.set("u_power", power)
        nebula.set("u_star", STAR_X, frame.starY)
        nebula.set("u_sun", sun.x, horizon(sun.x) - sun.height, sun.height)
        nebula.set("u_core", worlds.cores)
        nebula.set("u_n", worlds.coreCount)
        if (frame.set.view == View.STANDBY) {
            nebula.set("u_pole", night.firmament.pole[0], night.firmament.pole[1], night.firmament.pole[2])
            nebula.set("u_heart", night.firmament.heart[0], night.firmament.heart[1], night.firmament.heart[2])
            nebula.set("u_looks", Firmament.MIDDLE_X, Firmament.MIDDLE_Y, Firmament.SPREAD)
        }
        square.draw()
    }

    /** Draws the corona at half size, and the dial once for each size it has. */
    private fun corona(node: Eclipse, at: Rect, power: Float, t: Float) {
        val outer = min(at.width, at.height) / 2
        val shape = Triple(node.disc, outer, worlds.coreCount)
        if (shape != dialled) {
            dialFace.begin()
            dial.use()
            dial.set("u_disc", node.disc)
            dial.set("u_outer", outer)
            dial.set("u_n", worlds.coreCount)
            dial.set("u_wide", ECLIPSE_WIDE.toFloat())
            square.draw()
            dialled = shape
        }
        coronaLight.begin()
        corona.use()
        corona.texture("u_noise", 0, noise)
        corona.set("u_t", t)
        corona.set("u_load", worlds.cpuLoad * power + .30f * music.bands[0])
        corona.set("u_disc", node.disc)
        corona.set("u_outer", outer)
        corona.set("u_power", power)
        corona.set("u_breath", .82f + .18f * frame.breathe(6.0) + .22f * music.beat)
        corona.set("u_ring", music.ring, music.ringAt)
        corona.set("u_wide", ECLIPSE_WIDE.toFloat())
        corona.set("u_core", worlds.cores)
        corona.set("u_n", worlds.coreCount)
        square.draw()
    }

    /** Draws the colour of the light the gas carries over the windshield, and a row more for the last one to blend into. */
    private fun dye() {
        dyed.begin()
        GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
        GLES30.glScissor(0, 0, DYE_WIDE, sill + 1)
        dye.use()
        dye.texture("u_nebula", 0, sky.texture)
        dye.texture("u_shade", 1, glass.shade)
        gas.ink(dye, 2)
        dyedOf = gas.state
        dye.set("u_shift", frame.set.shiftX / WIDE, frame.set.shiftY / HIGH)
        // Behind a pane it goes on past the end, so the last row has its like to blend into.
        val end = if (sillHidden) 2f else sill / DYE_HIGH.toFloat()
        dye.set("u_fade", end - SILL_FADE, end)
        bent(dye)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
    }

    /** Draws the whole target with [program], bent as the drums bend the sky. */
    private fun bent(program: Program) {
        gas.speed(program, 7)
        program.set("u_since", (frame.clock - skyAt).toFloat().coerceIn(0f, .1f), gas.since)
        program.set("u_front", music.fronts)
        program.set("u_thump", music.thump)
        program.set("u_star", STAR_X, frame.heartY)
        square.strips(BENT_WIDE, BENT_HIGH)
    }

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
        if (frame.set.view == View.STANDBY) {
            body(limb, 640f, 600f, WIDE, 520f, pass)
            limb.set("u_t", t)
            limb.set("u_sun", sun.x, horizon(sun.x) - sun.height, sun.height)
            limb.set("u_day", sun.day)
            square.draw()
        }
        draw(boxes, frame.behind, pass)
        motes.draw(pass, power)
        if (frame.set.view == View.STANDBY && night.moonY > -100f) {
            body(luna, night.moonX, night.moonY, Night.LUNA_RADIUS * 2 + 4f, Night.LUNA_RADIUS * 2 + 4f, pass)
            luna.set("u_R", Night.LUNA_RADIUS)
            luna.set("u_phase", night.firmament.phase)
            // Behind the clock it dims, so the time still reads.
            luna.set("u_light", eased(since / 3f) * (if (night.moonX in 400f..880f && night.moonY in 90f..330f) .55f else 1f))
            luna.set("u_horizon", horizon(night.moonX.coerceIn(0f, WIDE)) - night.moonY)
            square.draw()
        }
        for (placed in frame.set.nodes) {
            val at = placed.at
            when (val node = placed.node) {
                is Ocean -> {
                    val r = worldOf(at)
                    body(ocean, at.center.x, at.center.y, r * 2 + 4f, r * 2 + 4f, pass)
                    ocean.set("u_R", r)
                    ocean.set("u_t", t)
                    ocean.set("u_level", worlds.ramLevel * power)
                    ocean.set("u_sea", weather.sea.heights)
                    ocean.set("u_star", frame.energy)
                    ocean.set("u_power", min(1f, since * 1.6f))
                    ocean.set("u_tint", node.tint.red, node.tint.green, node.tint.blue)
                    square.draw()
                }
                is Giant -> {
                    val r = worldOf(at)
                    // As wide as the rings, and as high as they stand on their tilt.
                    body(giant, at.center.x, at.center.y, r * 3.36f, r * 2 + 4f, pass)
                    giant.set("u_R", r)
                    giant.set("u_spin", worlds.spin)
                    giant.set("u_load", worlds.gpuLoad * power)
                    giant.set("u_star", frame.energy)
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
                    eclipse.set("u_light", if (pass > 0f) .75f - .60f * frame.energy else 1f - .38f * frame.energy)
                    eclipse.set("u_dialled", if (pass > 0f) 0f else power)
                    square.draw()
                    body(moon, x, y, node.disc * 2 + 8f, node.disc * 2 + 8f, pass)
                    moon.set("u_t", t)
                    moon.set("u_load", worlds.cpuLoad * power)
                    moon.set("u_temp", worlds.cpuHeat)
                    moon.set("u_heat", node.heat.red, node.heat.green, node.heat.blue)
                    moon.set("u_disc", node.disc)
                    moon.set("u_power", power)
                    square.draw()
                }
                is World -> {
                    body(world, at.center.x, at.center.y, at.width, at.height, pass)
                    world.set("u_R", min(at.width, at.height) / 2 - 14f)
                    world.set("u_spin", worlds.song.spin)
                    world.set("u_seed", worlds.song.seed)
                    world.set("u_lit", worlds.song.lit * if (pass > 0f) .45f else 1f)
                    // The song's world swells with its own bass.
                    world.set("u_grow", eased(worlds.song.grow) * (.965f + .07f * music.beat * music.playing))
                    world.set("u_moon", worlds.moonTurn)
                    world.set("u_a", worlds.song.a[0], worlds.song.a[1], worlds.song.a[2])
                    world.set("u_b", worlds.song.b[0], worlds.song.b[1], worlds.song.b[2])
                    world.set("u_c", worlds.song.c[0], worlds.song.c[1], worlds.song.c[2])
                    square.draw()
                }
                is Rotor -> {
                    val spun = worlds.rotor(node.fan) ?: continue
                    body(rotor, at.center.x, at.center.y, at.width + 12f, at.height + 12f, pass)
                    rotor.set("u_R", at.width / 2)
                    rotor.set("u_angle", spun.angle)
                    // The share of a turn it makes in a frame smears its blades that far.
                    rotor.set("u_blur", spun.speed / 360f / 60f * 1.6f)
                    rotor.set("u_max", spun.max)
                    rotor.set("u_tint", node.tint.red, node.tint.green, node.tint.blue)
                    rotor.set("u_fed", spun.fed[0], spun.fed[1], spun.fed[2])
                    square.draw()
                }
                else -> Unit
            }
        }
        ribbons.use()
        ribbons.texture("u_noise", 0, noise)
        ribbons.set("u_t", t)
        draw(ribbons, frame.strips, pass)
        draw(boxes, frame.front, pass)
        if (frame.letters.count > 0) {
            glyphs.use()
            glyphs.texture("u_atlas", 0, frame.atlas.texture)
            draw(glyphs, frame.letters, pass)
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
        /** Over how much of the screen's height the fine light fades where no pane hides its end. */
        const val SILL_FADE = .12f

        /** How many motes wander the open sky whatever plays, and how far down they are seen, in design pixels: to the console's glass. */
        const val WANDERING = 1_100
        const val MOTES_FLOOR = 346f

        /** How long an alarm burns before it sinks to a reminder, in seconds. */
        const val ALARM_SECONDS = 20.0

        /** One and a half refreshes: the middle of the second. */
        const val REST_MILLIS = 25L
    }
}
