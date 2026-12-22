package dev.cptdawn.cockpit.stage

import androidx.compose.ui.geometry.Rect
import dev.cptdawn.cockpit.panel.loadColor
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * What stirs the sky and the sea: it tells the gas what moves through it, and swings the Memory
 * ocean as the tablet feels the desk move.
 */
internal class Weather(private val frame: Frame, private val stage: Stage, private val gas: GasEngine, private val music: Music, private val worlds: Worlds, private val windshield: Windshield) {
    /** The Memory ocean's slop. */
    var slop = 0f
        private set

    /** How far the ocean's surface leans in its glass, following the tablet's own tilt as water does, and how fast it swings there. */
    var lean = 0f
        private set
    private var swing = 0f

    /** What the bodies in the gas were when it last heard. */
    private var solid = emptyList<Rect>()

    /** Follows the tablet's own tilt and any knock on the desk: the ocean swings level as water does, and a knock runs through the gas. */
    fun feel() {
        val seconds = frame.seconds
        slop = min(1f, slop * exp(-seconds / 1.8f) + abs(frame.telemetry.ram.glide.velocity) * seconds * 9f)
        swing += (stage.tilt.coerceIn(-1.2f, 1.2f) - lean) * seconds * 42f
        swing *= exp(-seconds * 2.4f)
        lean += swing * seconds
        val knock = stage.knocked()
        if (knock <= 0f) return
        slop = min(1f, slop + .55f * knock)
        swing += knock * (frame.random.nextFloat() - .5f) * 1.6f
        val x = frame.random.nextFloat() * WIDE
        gas.tell { burst(x, 760f, 500f * knock, 420f) }
    }

    /** Tells the gas what moves through it this frame: the star's wind, the bytes, the fingers, the shooting stars, the song's world. */
    fun stir() {
        val seconds = frame.seconds
        val cores = worlds.cores
        val beat = music.beat
        val since = frame.since
        val round = frame.set.nodes.filter { it.node is Ocean || it.node is Giant }.map { it.at }
        if (round != solid) {
            solid = round
            val circles = FloatArray(round.size * 3)
            for ((i, at) in round.withIndex()) {
                circles[i * 3] = at.center.x
                circles[i * 3 + 1] = at.center.y
                circles[i * 3 + 2] = worldOf(at) + 8f
            }
            gas.tell { bodies(circles) }
        }
        while (true) {
            val stroke = stage.stroke() ?: break
            val speed = 1f / stroke.seconds
            val vx = ((stroke.x1 - stroke.x0) * speed).coerceIn(-2_600f, 2_600f)
            val vy = ((stroke.y1 - stroke.y0) * speed).coerceIn(-2_600f, 2_600f)
            val fast = min(1f, sqrt(vx * vx + vy * vy) / 900f)
            // The finger's own light wanders from mint through cyan to violet.
            val turn = (frame.clock / 5.0 % 3.0).toFloat()
            val light = if (turn < 1f) mix(MINT, CYAN, turn) else if (turn < 2f) mix(CYAN, VIOLET, turn - 1f) else mix(VIOLET, MINT, turn - 2f)
            gas.tell { push(stroke.x1, stroke.y1, vx * .32f, vy * .32f, 46f, light.red * .30f * fast, light.green * .30f * fast, light.blue * .30f * fast) }
        }
        if (frame.full) {
            // The wind off each core, as hard and as bright as it is busy.
            val n = worlds.coreCount.toInt()
            val wind = FloatArray(n * 5)
            for (i in 0 until n) {
                val load = max(cores[i], frame.energy * .5f)
                val color = mix(loadColor(frame.energy), loadColor(load), .4f)
                val hard = seconds * (70f + 330f * load + 260f * beat)
                val light = seconds * (.12f + .36f * load + .4f * beat) * frame.power
                wind[i * 5] = (i + .5f) / n * TAU - TAU / 4
                wind[i * 5 + 1] = hard
                wind[i * 5 + 2] = color.red * light
                wind[i * 5 + 3] = color.green * light
                wind[i * 5 + 4] = color.blue * light
            }
            val y = frame.starY
            gas.tell {
                for (i in 0 until n) {
                    val dx = cos(wind[i * 5])
                    val dy = sin(wind[i * 5])
                    push(STAR_X + dx * WIND_FROM, y + dy * WIND_FROM, dx * wind[i * 5 + 1], dy * wind[i * 5 + 1], 28f, wind[i * 5 + 2], wind[i * 5 + 3], wind[i * 5 + 4])
                }
            }
            // The view's first light blows the whole sky outward.
            if (since < .5f) gas.tell { burst(STAR_X, y, 2_600f * seconds, 420f) }
        }
        for (placed in frame.set.nodes) when (val node = placed.node) {
            is Stream -> {
                val rate = flow(node.rate.value)
                if (rate <= 0f) continue
                val side = if (node.fromLeft) -1f else 1f
                val y = frame.starY + if (node.inward) -38f else 30f
                val push = seconds * 150f * rate * if (node.inward) -side else side
                val light = seconds * .22f * rate
                val color = node.color
                gas.tell { for (k in 0..3) push(STAR_X + side * (190f + 90f * k), y, push, 0f, 34f, color.red * light, color.green * light, color.blue * light) }
            }
            is World -> {
                // The song's colours rise off its world while it plays, on each drum the more.
                if (!node.playback.playing || !node.playback.shown) continue
                val at = placed.at.center
                val a = if (frame.count % 2 == 0) worlds.song.a else worlds.song.c
                val light = seconds * (.25f + 1.1f * music.bands[1] + 1.6f * beat)
                val red = a[0] * light
                val green = a[1] * light
                val blue = a[2] * light
                val rise = seconds * (60f + 420f * music.bands[0] + 300f * beat)
                gas.tell { push(at.x, at.y - 40f, rise * .5f, -rise, 60f, red, green, blue) }
            }
            else -> Unit
        }
        for (m in windshield.meteors) {
            val t = ((frame.clock - m.born) / Windshield.METEOR_SECONDS).toFloat()
            val gone = t * t * (3 - 2 * t) * .35f + t * .65f
            val light = seconds * 1.4f * m.strength * (1f - t)
            gas.tell { push(m.x + m.dx * gone, m.y + m.dy * gone, m.dx * seconds * 2.2f, m.dy * seconds * 2.2f, 24f, m.color.red * light, m.color.green * light, m.color.blue * light) }
        }
        gas.turn(seconds, stage.saving)
    }

    private companion object {
        /** How far from the star's heart its wind sets out: at the dial's rim, so its light leaves the dial clear. */
        const val WIND_FROM = 142f
    }
}
