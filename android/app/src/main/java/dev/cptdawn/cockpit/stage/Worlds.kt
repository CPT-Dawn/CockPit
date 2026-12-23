package dev.cptdawn.cockpit.stage

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import dev.cptdawn.cockpit.Glide
import dev.cptdawn.cockpit.panel.loadColor
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** The radius of a world's gauge, and of the world inside it. */
private fun gaugeOf(at: Rect): Float = min(at.width, at.height) / 2 - 11f

internal fun worldOf(at: Rect): Float = gaugeOf(at) - 11f

/**
 * The bodies in the sky: what each shows, eased from the readings, and the light drawn round it.
 * The Renderer paints the bodies themselves from what stands here.
 */
internal class Worlds(private val frame: Frame, private val music: Music, private val strip: Strip) {
    /** What the bodies show, read under the Telemetry's lock for the painting after it. */
    var cpuLoad = 0f
        private set
    var cpuHeat = 0f
        private set
    var ramLevel = 0f
        private set
    var gpuLoad = 0f
        private set

    /** How far round the song's moon is, or below zero for none. */
    var moonTurn = -1f
        private set

    /** The GPU's strength, eased, and how far the giant has turned. */
    var gpu = 0f
        private set
    var spin = 0f
        private set

    /** Each core's load, and how many of them there are. */
    val cores = FloatArray(64)
    var coreCount = 1f
        private set

    /** A fan's rotor: how far round it is and how fast it turns, in turns and in degrees a second, and how far it has gone over to Max. */
    class Spun(var speed: Float) {
        /** How hard it turns: 1 for a fan at about its most. */
        val hard: Float get() = speed / 1_300f

        var angle = 0f
        var max = 0f

        /** The light of the gas it swallows, how much it has had since it last hiccuped, and when that was. */
        val fed = FloatArray(3)
        var fill = 0f
        var hiccup = -99.0
    }

    private val rotors = HashMap<String, Spun>()

    /** The song's world: whose it is, how grown, how far turned, how lit, and its three colours. */
    class Song {
        var seed = 0f
        var grow = 0f
        var spin = 0f
        var lit = 0f
        val a = FloatArray(3) { .3f }
        val b = FloatArray(3) { .4f }
        val c = FloatArray(3) { .5f }
    }

    val song = Song()

    /** Follows the CPU and the GPU: the star's strength, the giant's, and the giant's own turning. */
    fun follow() {
        val telemetry = frame.telemetry
        val seconds = frame.seconds
        frame.energy += (telemetry.cpu.glide.value - frame.energy) * min(1f, seconds * 1.6f)
        gpu += (telemetry.gpu.glide.value - gpu) * min(1f, seconds * 1.6f)
        spin = (spin + seconds * (.012f + .10f * gpu)) % 1f
    }

    /** How hard the fans clear the sky: 0 with none turning, 1 with one at full speed. */
    fun draught(): Float = if (frame.full) (rotors.values.maxOfOrNull { it.hard } ?: 0f).coerceIn(0f, 1f) else 0f

    /** How the fan of that name turns, or null before it was first seen. */
    fun rotor(fan: String): Spun? = rotors[fan]

    fun eclipse(node: Eclipse, at: Rect) {
        cpuLoad = node.load.value.coerceIn(0f, 1f)
        cpuHeat = ((node.temperature.value - 30f) / 70f).coerceIn(0f, 1f)
        gatherCores(node)
        petals(node, at)
    }

    fun giant(node: Giant, at: Rect) {
        gpuLoad = node.load.value.coerceIn(0f, 1f)
        gauge(at, node.load, node.tint)
    }

    fun ocean(node: Ocean, at: Rect, sea: Sea) {
        ramLevel = node.level.value.coerceIn(0f, 1f)
        gauge(at, node.level, node.tint)
        spray(at, sea, node.tint)
    }

    /** The droplets over the [sea], each a bead drawn out along its way, and only those inside the glass. */
    private fun spray(at: Rect, sea: Sea, tint: Color) {
        if (sea.drops.isEmpty()) return
        val r = worldOf(at)
        val rest = 1f - 2f * ramLevel * frame.power
        val light = mix(tint, INK, .55f)
        for (drop in sea.drops) {
            val y = rest - drop.y
            val out = sqrt(drop.x * drop.x + y * y)
            // They fade before the limb, and dim behind the words in the middle as the sea does.
            val shown = min(1f, (GLASS - out) / .10f) * min(1f, .3f + out)
            if (shown <= 0f) continue
            val fast = sqrt(drop.across * drop.across + drop.up * drop.up)
            val half = max(drop.size * r, .7f)
            frame.front.box(at.center.x + drop.x * r, at.center.y + y * r, half * (1f + .5f * fast), half, half, light, .9f * shown * frame.power, angle = atan2(-drop.up, drop.across), glow = .5f)
        }
    }

    fun world(node: World, at: Rect) {
        grow(node)
        chorus(at)
    }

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
    private fun petals(node: Eclipse, at: Rect) {
        val front = frame.front
        val power = frame.power
        frame.starY = at.center.y
        val x = at.center.x
        val y = at.center.y
        val outer = min(at.width, at.height) / 2
        val ring = outer - 9f
        val near = node.disc + 12f
        val far = ring - 9f
        val n = coreCount.toInt()
        val half = min(1.7f, .15f * TAU * near / n)
        for (i in 0 until n) {
            val load = cores[i] * power
            val angle = angleAt((i + .5f) / n)
            val length = (far - near) * max(load, .02f)
            val middle = near + length / 2
            val color = loadColor(load)
            val busy = min(1f, load * 4f)
            // A needle of light: it leaves the limb faint and ends in a bright point at the core's load.
            front.box(
                x + cos(angle) * middle, y + sin(angle) * middle, length / 2 + half, half, half,
                color, .12f, mix(color, INK, .35f), .40f + .60f * busy, angle = angle, glow = .5f,
            )
            front.dot(x + cos(angle) * (near + length), y + sin(angle) * (near + length), half + .9f, mix(color, INK, .65f), .35f + .65f * busy, glow = .9f * busy)
        }
        val load = node.load.value.coerceIn(0f, 1f) * power
        strip.arc(x, y, ring, 0f, load, 3.2f, loadColor(load), .50f, 1f)
        val head = angleAt(load)
        val hx = x + cos(head) * ring
        val hy = y + sin(head) * ring
        val color = loadColor(load)
        front.spark(hx, hy, 11f, color, .6f * power, glow = .8f)
        front.box(hx, hy, 5f, .35f, .35f, INK, .7f * power, soft = 13f, add = 1f, glow = .6f)
        front.box(hx, hy, .35f, 5f, .35f, INK, .7f * power, soft = 13f, add = 1f, glow = .6f)
        front.dot(hx, hy, 2.9f, INK, power, glow = 1.4f)
    }

    /** The 270 degree gauge round a world: its groove and ticks, the lit part, and the bright bead at its head. */
    private fun gauge(at: Rect, glide: Glide, tint: Color) {
        val front = frame.front
        val power = frame.power
        val x = at.center.x
        val y = at.center.y
        val r = gaugeOf(at)
        val share = glide.value.coerceIn(0f, 1f) * power
        strip.arc(x, y, r, .625f, .75f * power, 4f, SLATE, .13f, .13f)
        for (i in 0..10) {
            val angle = angleAt(.625f + .075f * i)
            if (i > 10 * power) break
            front.box(x + cos(angle) * (r + 7.5f), y + sin(angle) * (r + 7.5f), 2f, .5f, 0f, SLATE, if (i <= share * 10) .75f else .32f, angle = angle)
        }
        strip.arc(x, y, r, .625f, .75f * share, 4f, tint, .45f, 1f)
        val angle = angleAt(.625f + .75f * share)
        val bx = x + cos(angle) * r
        val by = y + sin(angle) * r
        front.spark(bx, by, 13f, tint, .7f * power, glow = 1f)
        front.dot(bx, by, 3f, INK, power, glow = 1.2f)
    }

    fun turn(node: Rotor) {
        val seconds = frame.seconds
        val spun = rotors.getOrPut(node.fan) { Spun(node.degreesPerSecond) }
        // A real fan needs a second or two to spin up or down.
        spun.speed += (node.degreesPerSecond - spun.speed) * (1f - exp(-seconds * 3.3f))
        spun.angle = (spun.angle + spun.speed / 360f * seconds) % 1f
        spun.max += ((if (node.max) 1f else 0f) - spun.max) * min(1f, seconds * 4f)
    }

    private fun grow(node: World) {
        val seconds = frame.seconds
        moonTurn = if (node.playback.shown) node.playback.fraction(frame.now) ?: ((frame.clock / 24.0) % 1.0).toFloat() else -1f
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

    /** The music round the song's world: a ray for each band, mirrored down both sides, the lowest at the foot. */
    private fun chorus(at: Rect) {
        val bands = music.bands
        val front = frame.front
        if (bands.all { it < .02f }) return
        val r = min(at.width, at.height) / 2 + 1f
        val each = 5
        val rays = bands.size * each
        val low = Color(song.a[0], song.a[1], song.a[2])
        val high = Color(song.c[0], song.c[1], song.c[2])
        for (i in 0 until rays) {
            val along = (i + .5f) / each - .5f
            val k = floor(along).toInt()
            val f = along - k
            val loud = bands[k.coerceIn(0, bands.size - 1)] * (1 - f) + bands[(k + 1).coerceIn(0, bands.size - 1)] * f
            // Each ray flickers a little on its own, so neighbours never move as one block.
            val long = (.4f + 9f * loud * (.72f + .28f * sin(frame.clock * 9 + i * 2.4).toFloat())) / 2
            val color = mix(low, high, i / (rays - 1f))
            for (side in intArrayOf(-1, 1)) {
                val angle = TAU / 4 + side * (i + .5f) / rays * TAU / 2
                front.box(at.center.x + cos(angle) * (r + long), at.center.y + sin(angle) * (r + long), long + .8f, .9f, .9f, color, .5f * song.lit, mix(color, INK, .5f), (.35f + .65f * loud) * song.lit, angle = angle, glow = .5f)
            }
        }
    }

    private companion object {
        /** How far from a world's middle its droplets still show, in its radii: just inside the glass. */
        const val GLASS = .97f
    }
}
