package dev.cptdawn.cockpit.stage

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import dev.cptdawn.cockpit.Reading
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Where the PC's work turns to gas. The CPU, the GPU, the memory, the network and the disks each breathe it
 * out from their own place in the sky: the harder one works, the more of the sky is its gas ([shares]), and the
 * warmer the gas comes out ([warmed]). The one that works hardest puffs a smoke ring with each breath.
 */
internal class Vents(private val frame: Frame, private val music: Music, private val worlds: Worlds, private val tell: (Gas.() -> Unit) -> Unit) {
    /** How hard each works, how warm its gas is, how much light it gives off a second, eased, and how far through its breath it is, all but the light from 0 to 1. */
    private val busy = FloatArray(Vent.entries.size)
    private val heat = FloatArray(Vent.entries.size)
    private val gives = FloatArray(Vent.entries.size)
    private val breath = FloatArray(Vent.entries.size)

    /** The one that puffs a ring now, for this frame alone. */
    private var puffs: Vent? = null

    /** How far round the giant its vents have gone, in turns. */
    private var orbit = 0f

    fun breathe() {
        measure()
        inhale()
        for (placed in frame.set.nodes) when (val node = placed.node) {
            is Eclipse -> star()
            is Giant -> giant(node, placed.at)
            is Ocean -> ocean(node, placed.at)
            is Stream -> stream(node)
            else -> Unit
        }
        for ((vent, fromLeft) in LANES) if (puffs == vent) puff(STAR_X + (if (fromLeft) -1 else 1) * 430f, frame.starY, 20f, 11f, 60f, warmed(CYAN, heat[vent.ordinal]))
    }

    /** Reads how hard each works. Memory is never empty, so only what stands over half of it counts, and what comes or goes. */
    private fun measure() {
        val telemetry = frame.telemetry
        val level = telemetry.ram.glide.value
        fun bytes(one: Reading, other: Reading, full: Float) = tenfolds(max(one.glide.value, other.glide.value), full).pow(2)
        fun set(vent: Vent, work: Float, warmth: Float) {
            busy[vent.ordinal] = work.coerceIn(0f, 1f)
            heat[vent.ordinal] = warmth.coerceIn(0f, 1f)
        }
        fun celsius(of: Reading) = of.glide.value.takeIf { of.latest != null }
        val cpu = frame.energy.coerceIn(.05f, 1f)
        val gpu = worlds.gpu.coerceIn(0f, 1f)
        set(Vent.CPU, cpu.pow(.75f), warmth(cpu, celsius(telemetry.cpuTemperature), hot = 90f))
        set(Vent.GPU, gpu.pow(.75f), warmth(gpu, celsius(telemetry.gpuTemperature), hot = 85f))
        set(Vent.MEMORY, ((level - .5f) / .45f).coerceIn(0f, 1f).pow(1.5f) + min(.5f, abs(telemetry.ram.glide.velocity) * 4f), (level - .4f) / .5f)
        val network = bytes(telemetry.receive, telemetry.transmit, full = 1e8f)
        set(Vent.NETWORK, network, network)
        val disk = bytes(telemetry.read, telemetry.write, full = 1e9f)
        set(Vent.DISK, disk, disk)
    }

    /** Shares the sky out, and moves each one's breath on: a deep and slow one at rest, a quicker one at work. */
    private fun inhale() {
        val seconds = frame.seconds
        val top = busy.max()
        val parts = shares(busy)
        puffs = null
        // While music plays its dyes own the sky, and the PC's gas stands back.
        val shown = (1f - .75f * music.playing) * frame.power
        for (vent in Vent.entries) {
            val i = vent.ordinal
            gives[i] += (parts[i] * (LEAST_LIGHT + MOST_LIGHT * top) * shown - gives[i]) * min(1f, seconds * 1.5f)
            val was = breath[i]
            breath[i] = (was + seconds * (.13f + .22f * busy[i])) % 1f
            if (was < .5f && breath[i] >= .5f && busy[i] == top && music.playing < .3f) puffs = vent
        }
    }

    /** The light [vent] gives off in this frame: most of it at the height of its breath. */
    private fun light(vent: Vent): Float = frame.seconds * gives[vent.ordinal] * (.4f + 1.2f * sin(breath[vent.ordinal] * TAU / 2).pow(2))

    /** A smoke ring round ([x], [y]). */
    private fun puff(x: Float, y: Float, radius: Float, width: Float, speed: Float, color: Color) =
        tell { ring(x, y, radius, width, speed, color.red * RING_LIGHT, color.green * RING_LIGHT, color.blue * RING_LIGHT) }

    /** The wind off each core, as hard and as bright as it is busy. */
    private fun star() {
        val seconds = frame.seconds
        val beat = music.beat
        val n = worlds.coreCount.toInt()
        val y = frame.starY
        val warm = heat[Vent.CPU.ordinal]
        val each = Vent.CPU.each(light(Vent.CPU)) / (0 until n).sumOf { EVEN + worlds.cores[it].toDouble() }.toFloat()
        // For each its angle, how hard it blows and its light in three colours. New each frame, as the gas's thread reads it later.
        val wind = FloatArray(n * 5)
        for (i in 0 until n) {
            val load = worlds.cores[i]
            val color = warmed(MINT, max(warm, .5f * (warm + load)))
            val light = each * (EVEN + load)
            wind[i * 5] = angleAt((i + .5f) / n)
            wind[i * 5 + 1] = seconds * (60f + 190f * max(load, frame.energy * .5f) + 260f * beat)
            wind[i * 5 + 2] = color.red * light
            wind[i * 5 + 3] = color.green * light
            wind[i * 5 + 4] = color.blue * light
        }
        tell {
            for (o in wind.indices step 5) {
                val dx = cos(wind[o])
                val dy = sin(wind[o])
                push(STAR_X + dx * WIND_FROM, y + dy * WIND_FROM, dx * wind[o + 1], dy * wind[o + 1], Vent.CPU.reach, wind[o + 2], wind[o + 3], wind[o + 4])
            }
        }
        if (puffs == Vent.CPU) puff(STAR_X, y, 176f, 16f, 110f, warmed(MINT, warm))
    }

    /** The giant boils off along its limb, and its gas goes round with it before it strays. */
    private fun giant(node: Giant, at: Rect) {
        val seconds = frame.seconds
        val work = busy[Vent.GPU.ordinal]
        val color = warmed(node.tint, heat[Vent.GPU.ordinal])
        orbit = (orbit + seconds * (.05f + .25f * work)) % 1f
        val from = orbit
        val x = at.center.x
        val y = at.center.y
        val r = worldOf(at) + 20f
        val light = Vent.GPU.each(light(Vent.GPU))
        val round = seconds * (90f + 420f * work)
        val out = seconds * (30f + 120f * work)
        tell {
            for (i in 0 until Vent.GPU.places) {
                val angle = angleAt(from + i / Vent.GPU.places.toFloat())
                val dx = cos(angle)
                val dy = sin(angle)
                push(x + dx * r, y + dy * r, dx * out - dy * round, dy * out + dx * round, Vent.GPU.reach, color.red * light, color.green * light, color.blue * light)
            }
        }
        if (puffs == Vent.GPU) puff(x, y, r + 6f, 12f, 90f, color)
    }

    /** Mist rises off the ocean's glass and sways. */
    private fun ocean(node: Ocean, at: Rect) {
        val seconds = frame.seconds
        val color = warmed(mix(node.tint, CYAN, .5f), heat[Vent.MEMORY.ordinal])
        val x = at.center.x
        val y = at.center.y
        val r = worldOf(at) + 18f
        val light = Vent.MEMORY.each(light(Vent.MEMORY))
        val rise = seconds * (60f + 200f * busy[Vent.MEMORY.ordinal])
        val sway = sin(frame.clock * .7).toFloat() * .6f
        tell {
            for (i in 0 until Vent.MEMORY.places) {
                val angle = angleAt((i - (Vent.MEMORY.places - 1) / 2f) * .085f)
                push(x + cos(angle) * r, y + sin(angle) * r, rise * (cos(angle) + sway), -rise, Vent.MEMORY.reach, color.red * light, color.green * light, color.blue * light)
            }
        }
        if (puffs == Vent.MEMORY) puff(x, y, r + 6f, 12f, 90f, color)
    }

    /** Bytes in flight leave a wake along their lane. */
    private fun stream(node: Stream) {
        val rate = flow(node.rate.value)
        if (rate <= 0f) return
        val vent = if (node.fromLeft) Vent.NETWORK else Vent.DISK
        val side = node.side
        val y = frame.starY + node.lane
        // The two lanes on a side share its light, and the fuller one gets more of it.
        val both = frame.set.nodes.sumOf { val other = it.node; if (other is Stream && other.fromLeft == node.fromLeft) flow(other.rate.value).toDouble() else 0.0 }.toFloat()
        val push = frame.seconds * 330f * rate * if (node.inward) -side else side
        val light = vent.each(light(vent)) * rate / both
        val color = warmed(node.color, heat[vent.ordinal])
        tell { for (k in 0 until vent.places) push(STAR_X + side * (190f + 68f * k), y, push, 0f, vent.reach, color.red * light, color.green * light, color.blue * light) }
    }

    private companion object {
        /** How far from the star's heart its wind sets out: past the dial's rim, where the dial no longer keeps the gas dim. */
        const val WIND_FROM = 168f

        /** The light all of them give off together in a second: at rest, and how much more when one works its hardest. */
        const val LEAST_LIGHT = 7f
        const val MOST_LIGHT = 22f

        /** What an idle core counts for beside a busy one's 1. */
        const val EVEN = .25f

        const val RING_LIGHT = .34f

        /** The two whose gas comes off lanes, and whether those lie on the left. */
        val LANES = listOf(Vent.NETWORK to true, Vent.DISK to false)
    }
}

/**
 * What gives off gas, [reach] pixels wide at each of its [places]. The star's are its cores, which share its light by their loads.
 * [lingers] is how much of the same gas is seen in the sky beside the giant's, as measured on the tablet: the star's wind blows
 * straight into the fans, and the wake of a stream lies far from them.
 */
internal enum class Vent(val reach: Float, val places: Int, val lingers: Float) {
    CPU(20f, 1, .57f),
    GPU(26f, 7, 1f),
    MEMORY(24f, 7, 1f),
    NETWORK(34f, 5, 1.7f),
    DISK(34f, 5, 1.55f);

    /** How bright each place is lit for all of them to give off [light]: a wide one is lit less, and one whose gas lingers, so the same light fills as much of the sky from any vent. */
    fun each(light: Float): Float = light * 400f / (reach * reach * places * lingers)
}

/** How much of the sky's gas each vent gives, from how [busy] each is: together 1, and one that is twice as busy as another gives four times as much. */
internal fun shares(busy: FloatArray): FloatArray {
    val all = busy.sumOf { (it * it).toDouble() }.toFloat()
    return FloatArray(busy.size) { if (all > 0f) busy[it] * busy[it] / all else 0f }
}

/** How hard [bytesPerSecond] works a link or a disk, 0 to 1: nothing at ten thousandth of what it does at [full], and a step for each tenfold. */
internal fun tenfolds(bytesPerSecond: Float, full: Float): Float = if (bytesPerSecond <= full / 1e4f) 0f else min(1f, 1f + log10(bytesPerSecond / full) / 4f)

/** How warm the gas of a processor is, 0 to 1, by its [load] and, where the Host can read it, its temperature, from 45 degrees to [hot] ones. */
internal fun warmth(load: Float, celsius: Float?, hot: Float): Float = if (celsius == null) load else .6f * load + .5f * ((celsius - 45f) / (hot - 45f)).coerceIn(0f, 1f)

/** The colour of new gas from a vent of the colour [own], at a [heat] of 0 to 1: its own while it is cool, then gold, then coral. It cools by itself as it ages (see [Gas.cool]). */
internal fun warmed(own: Color, heat: Float): Color = when {
    heat <= COOL -> own
    heat < WARM -> mix(own, GOLD, (heat - COOL) / (WARM - COOL))
    else -> mix(GOLD, CORAL, min(1f, (heat - WARM) / (1f - WARM)))
}

private const val COOL = .4f
private const val WARM = .68f
private val GOLD = Color(0xFFFFB63D)
private val CORAL = Color(0xFFFF4A38)
