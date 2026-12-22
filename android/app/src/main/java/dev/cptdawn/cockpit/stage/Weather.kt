package dev.cptdawn.cockpit.stage

import androidx.compose.ui.geometry.Rect
import dev.cptdawn.cockpit.panel.loadColor
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * What stirs the sky and the sea: it tells the gas what moves through it, and strikes the Memory
 * ocean when its level, the music or a knock on the desk does.
 */
internal class Weather(private val frame: Frame, private val stage: Stage, private val gas: GasEngine, private val music: Music, private val worlds: Worlds, private val windshield: Windshield) {
    /** The Memory ocean's surface. */
    val sea = Sea()

    /** When the view the sea last filled came up. */
    private var filled = -1.0

    /** Where the last knock struck the sea, and how much of it still counts, 0 to 1: a desk rings on, and that is no new knock. */
    private var struck = 0f
    private var rings = 0f

    /** What the bodies in the gas were when it last heard. */
    private var solid = emptyList<Rect>()

    /** Moves the sea: the glass filling up, a change of the memory's level and a knock on the desk each strike it, and the [Dance] does too. A knock runs through the gas too. */
    fun feel() {
        val seconds = frame.seconds
        if (frame.full && frame.shownAt != filled) {
            filled = frame.shownAt
            sea.sway(1f)
        }
        sea.sway(frame.telemetry.ram.glide.velocity * seconds * SLOSHES)
        val knock = stage.knocked()
        rings *= exp(-seconds / RINGS_ON)
        if (knock > rings) {
            // A knock that grows over a few samples strikes one place, each time by what it grew.
            val fresh = rings < .05f
            if (fresh) struck = frame.random.nextFloat() * 1.2f - .6f
            sea.strike(struck, (if (fresh) .4f else 0f) + .6f * (knock - rings), .2f)
            rings = knock
        }
        if (knock > 0f) {
            val x = frame.random.nextFloat() * WIDE
            gas.tell { burst(x, 760f, 500f * knock, 420f) }
        }
        sea.step(seconds)
    }

    /** Tells the gas what moves through it this frame: the star's wind, the bytes, the fingers, the shooting stars, the song's world. */
    fun stir() {
        val seconds = frame.seconds
        val cores = worlds.cores
        val beat = music.beat
        val since = frame.since
        val round = frame.set.nodes.filter { it.node is Ocean || it.node is Giant }.map { it.at }
        if (round != solid) {
            val circles = FloatArray(round.size * 3)
            for ((i, at) in round.withIndex()) {
                circles[i * 3] = at.center.x
                circles[i * 3 + 1] = at.center.y
                circles[i * 3 + 2] = worldOf(at) + 8f
            }
            if (gas.tell { bodies(circles) }) solid = round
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
                // While music plays its dyes own the sky, and the star's own light stands back.
                val light = seconds * (.12f + .36f * load) * (1f - .75f * music.playing) * frame.power
                wind[i * 5] = angleAt((i + .5f) / n)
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
                val side = node.side
                val y = frame.starY + node.lane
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
            val t = m.age(frame.clock)
            val gone = m.gone(t)
            val light = seconds * 1.4f * m.strength * (1f - t)
            gas.tell { push(m.x + m.dx * gone, m.y + m.dy * gone, m.dx * seconds * 2.2f, m.dy * seconds * 2.2f, 24f, m.color.red * light, m.color.green * light, m.color.blue * light) }
        }
        // Music is worth every frame: a beat between two steps would come late.
        gas.turn(seconds, if (stage.saving) 15 else if (music.playing > .05f) 60 else 30)
    }

    private companion object {
        /** How far from the star's heart its wind sets out: at the dial's rim, so its light leaves the dial clear. */
        const val WIND_FROM = 142f

        /** How hard the sea sways for each share of the memory that comes or goes. */
        const val SLOSHES = 7f

        /** How long a knock rings on in the desk, in seconds. */
        const val RINGS_ON = .12f
    }
}
