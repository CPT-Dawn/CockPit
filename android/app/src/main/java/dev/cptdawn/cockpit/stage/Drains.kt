package dev.cptdawn.cockpit.stage

import androidx.compose.ui.graphics.Color
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

/**
 * The fans as the sky's drains: each draws the gas in from all round, as hard as the real fan turns, swallows it
 * and lights up in its colour. One that has had its fill hiccups, and puffs a small heart towards the star.
 */
internal class Drains(private val frame: Frame, private val music: Music, private val worlds: Worlds, private val gas: GasEngine) {
    /** What the gas last heard: four floats for each drain. */
    private var told = FloatArray(0)

    /** When any of them last hiccuped: they take turns. */
    private var hiccup = -APART

    fun draw() {
        val fans = if (frame.full) frame.set.nodes.filter { it.node is Rotor } else emptyList()
        val drains = FloatArray(fans.size * 4)
        for ((i, placed) in fans.withIndex()) {
            val spun = worlds.rotor((placed.node as Rotor).fan) ?: continue
            val x = placed.at.center.x
            val y = placed.at.center.y
            swallow(spun, gas.drunk, i * 3)
            if (spun.fill > FULL && frame.clock - hiccup > APART && music.playing < .3f) {
                hiccup = frame.clock
                spun.hiccup = hiccup
                spun.fill = 0f
                // Clear of the words over either fan.
                heart(x + if (x < STAR_X) 8f else -52f, y - 58f)
            }
            // It holds its breath over a hiccup, or it would draw its own heart straight back in.
            val held = ((frame.clock - spun.hiccup - HOLDS) / 1.5).toFloat().coerceIn(.06f, 1f)
            drains[i * 4] = x
            drains[i * 4 + 1] = y
            drains[i * 4 + 2] = placed.at.width / 2 + 4f
            // A song's own figures come first: the fans only sip at them.
            drains[i * 4 + 3] = PULL * spun.hard * held * (1f - .6f * music.playing)
            val spin = frame.seconds * SPIN * spun.hard * held
            gas.tell { well(x, y, 0f, spin, 36f) }
        }
        if (drains.size != told.size || drains.indices.any { abs(drains[it] - told[it]) > 4f }) if (gas.tell { drains(drains) }) told = drains
    }

    /** Takes in what the gas says this drain swallowed: three floats of [drunk] from [at] on. */
    private fun swallow(spun: Worlds.Spun, drunk: FloatArray, at: Int) {
        val eases = 1f - exp(-frame.seconds * 5f)
        for (k in 0..2) {
            val light = drunk.getOrElse(at + k) { 0f }
            spun.fed[k] += (min(1f, light / FEEDS) - spun.fed[k]) * eases
            spun.fill += light * frame.seconds
        }
    }

    /** A heart of sparks round ([x], [y]) that hangs there for a moment, until the gas takes it along. */
    private fun heart(x: Float, y: Float) = gas.tell {
        for (i in 0 until HEART_SPARKS) {
            val t = 2 * PI * i / HEART_SPARKS
            val dx = (sin(t) * sin(t) * sin(t)).toFloat()
            val dy = (-(13 * cos(t) - 5 * cos(2 * t) - 2 * cos(3 * t) - cos(4 * t)) / 16).toFloat()
            spray(x + dx * HEART_SIZE, y + dy * HEART_SIZE, dx * 9f, dy * 9f - 26f, 0f, 1, 2.6f, 2.1f, HEART.red * 1.4f, HEART.green * 1.4f, HEART.blue * 1.4f)
        }
        push(x, y, 0f, -40f, 17f, HEART.red * .35f, HEART.green * .35f, HEART.blue * .35f)
    }

    private companion object {
        /** How fast the gas goes in over the rim of a rotor that turns its hardest, in pixels a second, and how hard it is turned round there, in pixels a second each second. */
        const val PULL = 300f
        const val SPIN = 1_500f

        /** How much light a second makes the rotor glow in full, in each colour, and how much fills it up. */
        const val FEEDS = 3_200f
        const val FULL = 70_000f

        /** How far apart two hiccups are at least, and how long one lasts, in seconds. */
        const val APART = 25.0
        const val HOLDS = 1.4

        const val HEART_SPARKS = 40
        const val HEART_SIZE = 22f
        val HEART = Color(0xFFFF6FA8)
    }
}
