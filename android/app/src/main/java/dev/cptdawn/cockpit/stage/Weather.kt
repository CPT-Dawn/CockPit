package dev.cptdawn.cockpit.stage

import androidx.compose.ui.geometry.Rect
import kotlin.math.min
import kotlin.math.sqrt

/**
 * What stirs the sky and the sea: it tells the gas what moves through it, and strikes the Memory
 * ocean when its level changes.
 */
internal class Weather(private val frame: Frame, private val stage: Stage, private val gas: GasEngine, private val music: Music, private val worlds: Worlds, private val windshield: Windshield) {
    /** The Memory ocean's surface. */
    val sea = Sea()

    private val vents = Vents(frame, music, worlds) { gas.tell(it) }
    private val drains = Drains(frame, music, worlds, gas)

    /** When the view the sea last filled came up. */
    private var filled = -1.0

    /** What the bodies in the gas were when it last heard. */
    private var solid = emptyList<Rect>()

    /** How far down the star was when it last heard. */
    private var starred = -1f

    /** Moves the sea: the glass filling up and a change of the memory's level each sway it, and the [Dance] strikes it too. */
    fun rock() {
        val seconds = frame.seconds
        if (frame.full && frame.shownAt != filled) {
            filled = frame.shownAt
            sea.sway(1f)
        }
        sea.sway(frame.telemetry.ram.glide.velocity * seconds * SLOSHES)
        sea.step(seconds)
    }

    /** Tells the gas what moves through it this frame: what the PC's work gives off, the fans, the fingers, the shooting stars, the song's world. */
    fun stir() {
        val seconds = frame.seconds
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
        val heart = frame.heartY
        if (heart != starred && gas.tell { star(STAR_X, heart) }) starred = heart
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
            vents.breathe()
            // The view's first light blows the whole sky outward.
            val y = frame.starY
            if (since < .5f) gas.tell { burst(STAR_X, y, 2_600f * seconds, 420f) }
        }
        drains.draw()
        for (placed in frame.set.nodes) when (val node = placed.node) {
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
        gas.turn(seconds, if (stage.saving) 10 else 30)
    }

    private companion object {
        /** How hard the sea sways for each share of the memory that comes or goes. */
        const val SLOSHES = 7f
    }
}
