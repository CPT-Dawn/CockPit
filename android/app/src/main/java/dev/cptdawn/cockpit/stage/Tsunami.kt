package dev.cptdawn.cockpit.stage

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sin

/**
 * The great wave a drop sends through the sky: a wall of gas from each side of the screen, each in a
 * colour of its own with its crest curling over, which race to the star and clash there in a splash.
 * The walls keep the song's time, so the clash falls on a beat. A big drum on its own sends a
 * [roll], one lower wall that crosses the whole screen.
 */
internal class Tsunami(private val frame: Frame, private val music: Music, private val sea: Sea, private val tell: (Gas.() -> Unit) -> Unit) {
    /** One wall on its way: from [from] to [to] across the screen in [lasts] seconds, [hard] 0 to 1, in its [dye]. */
    private class Wall(val from: Float, val to: Float, val lasts: Float, val hard: Float, val dye: FloatArray, val foam: FloatArray) {
        var age = 0f
        val way = if (to > from) 1f else -1f

        /** It gathers speed as it comes. */
        val at: Float get() = (age / lasts).coerceIn(0f, 1f).let { from + (to - from) * it * (.55f + .45f * it) }
        val speed: Float get() = abs(to - from) / lasts * (.55f + .9f * (age / lasts).coerceIn(0f, 1f))
    }

    private val walls = ArrayList<Wall>()

    /** What the clash throws up on each side: the two walls' own dyes. */
    private val splash = Array(2) { FloatArray(3) }
    private var clash = 0f
    private var clashIn = 0f
    private var since = 99f

    /** Whether the great wave runs. */
    val runs: Boolean get() = clash > 0f

    /** Sends both walls out, [hard] 0 to 1. A second drop while they run is theirs too. */
    fun rise(hard: Float, left: FloatArray, right: FloatArray, foam: FloatArray) {
        if (runs) return
        val lasts = beats(1.15f)
        sea.sway(hard)
        // Copies, as the album's dyes go on changing.
        splash[0] = left.copyOf()
        splash[1] = right.copyOf()
        walls += Wall(-60f, STAR_X - 40f, lasts, hard, splash[0], foam)
        walls += Wall(WIDE + 60f, STAR_X + 40f, lasts, hard, splash[1], foam)
        clash = hard
        clashIn = lasts
        since = 0f
    }

    /** One lower wall from the [side] given, below zero from the left; none so soon after another. */
    fun roll(side: Float, hard: Float, dye: FloatArray, foam: FloatArray) {
        if (since < ROLL_APART || walls.isNotEmpty()) return
        since = 0f
        val leftward = side > 0f
        walls += Wall(if (leftward) WIDE + 60f else -60f, if (leftward) -120f else WIDE + 120f, beats(1.7f), .55f * hard, dye.copyOf(), foam)
    }

    /** About [seconds], as a whole number of beats from the next one where the tempo is sure. */
    private fun beats(seconds: Float): Float {
        val ear = music.ear
        if (ear.sure < .35f || ear.tempo <= 0f) return seconds
        val beat = 1f / ear.tempo
        val next = (1f - music.phase) * beat
        return (next + beat * max(0f, round((seconds - next) / beat))).coerceIn(.7f, 2.4f)
    }

    fun move() {
        val seconds = frame.seconds
        since += seconds
        for (wall in walls) {
            wall.age += seconds
            push(wall, seconds)
        }
        walls.removeAll { it.age >= it.lasts }
        if (clash <= 0f) return
        clashIn -= seconds
        if (clashIn > 0f) return
        clash(clash)
        clash = 0f
    }

    /** Drives the gas in a wall: forward all the way down, harder towards the crest, where it curls over and throws foam ahead. */
    private fun push(wall: Wall, seconds: Float) {
        val x = wall.at
        val way = wall.way
        val hard = wall.hard
        val speed = wall.speed
        val crest = CREST_LOW - (CREST_LOW - CREST_HIGH) * hard
        // The wall takes the gas up to its own speed within a tenth of a second.
        val drive = min(1f, seconds * 10f) * speed
        val light = seconds * (3f + 8f * hard)
        val dye = wall.dye
        val foam = wall.foam
        val curl = seconds * 5_200f * hard * way
        val sway = sin(frame.clock * 5.0).toFloat() * 14f
        val spray = if (frame.count % 2 == 0) (3 + 9 * hard).toInt() else 0
        tell {
            for (k in 0 until SLICES) {
                val down = k / (SLICES - 1f)
                // It leans: the crest runs ahead of its foot.
                val at = x + way * 70f * (1f - down) * (1f - down)
                val y = crest + (HIGH + 20f - crest) * down
                val share = 1f - .45f * down
                push(at, y, way * drive * share, -drive * .30f * share, 52f, dye[0] * light * share, dye[1] * light * share, dye[2] * light * share)
            }
            // The crest rolls over forward, its foam along the edge.
            well(x + way * 60f, crest + 34f, 0f, curl, 72f)
            for (k in 0..4) {
                // The foam runs down the wall's face, thinner towards its foot.
                val share = 1f - k * .17f
                push(x + way * (92f - 13f * k), crest + 6f + sway + 34f * k, way * drive * .4f, drive * .10f, 13f, foam[0] * light * share, foam[1] * light * share, foam[2] * light * share)
            }
            if (spray > 0) spray(x + way * 84f, crest, way * speed * .9f, -190f * hard, 170f, spray, 1.1f, 1.6f, foam[0], foam[1], foam[2])
        }
    }

    /** The walls meet at the star: what they carried has nowhere to go but up and out. */
    private fun clash(hard: Float) {
        val y = frame.starY
        music.front(STAR_X, y, 78f * hard)
        sea.heave(1f)
        sea.strike(0f, hard, .3f)
        val left = splash[0]
        val right = splash[1]
        tell {
            burst(STAR_X, y, 1_900f * hard, 380f)
            // The splash climbs on both sides of the star, each side's own water under a head of foam, and falls outward.
            for (side in -1..1 step 2) for (k in 0..3) {
                val dye = if (side < 0) left else right
                val x = STAR_X + side * (150f + 34f * k)
                val up = (2_700f - 420f * k) * hard
                push(x, SEAM - 40f * k, side * (240f + 260f * k) * hard, -up, 50f, dye[0] * .7f, dye[1] * .7f, dye[2] * .7f)
                push(x, SEAM - 90f - 50f * k, side * 200f * hard, -up * .6f, 24f, FOAM * .8f, FOAM * .95f, FOAM)
            }
            for (k in -3..3) spray(STAR_X + k * 60f, SEAM - 30f, k * 250f, -(900f - 90f * abs(k)) * hard, 340f, (52 * hard).toInt(), 2.4f, 2.3f, .85f, .95f, 1f)
        }
    }

    private companion object {
        /** How many pushes make a wall from crest to foot. */
        const val SLICES = 8

        /** How high up the screen the crest of the lowest and the highest wall runs, in design pixels. */
        const val CREST_LOW = 250f
        const val CREST_HIGH = 70f

        /** How bright the foam on the splash is. */
        const val FOAM = .8f

        /** The least between two waves, in seconds: a wave that always runs is no wave. */
        const val ROLL_APART = 9f
    }
}
