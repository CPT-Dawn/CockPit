package dev.cptdawn.cockpit.stage

import androidx.compose.ui.graphics.Color
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The gas's dance to the music. Each part of the sound has a part of the flow: the bass throws rings
 * and fronts out from the star, the eight bands stand as fountains along the console's edge, the
 * voice turns two whirls round the star, the snare drives streams together, the hats throw motes.
 * A lull draws the sky in, and the drop throws it all out again. The [figure] a drum dances changes
 * every few bars, so a song on repeat never looks the same twice.
 */
internal class Dance(private val frame: Frame, private val music: Music, private val worlds: Worlds, private val sea: Sea, private val tell: (Gas.() -> Unit) -> Unit) {
    /** The album's three colours made vivid, eased so a new song's blend in; the dance turns through them. */
    private val dyes = Array(3) { floatArrayOf(.3f, .9f, .8f) }
    private var turned = 0

    /** Which way the drums throw the gas, and how many more kicks and snares until that changes. */
    private var figure = 0
    private var left = KICKS_A_FIGURE
    private var snares = 0

    /** How far round the star the two whirls have gone, in radians, and how hard they turn. */
    private var round = 0f
    private var whirl = 0f

    private val tsunami = Tsunami(frame, music, sea, tell)


    fun move() {
        dye()
        val play = music.playing
        val full = music.intensity
        val y = frame.starY
        val lasts = Gas.INK_LASTS + 2.6f * worlds.draught()
        tell {
            // The fans clear the sky, so the light may last until it gets to them, and cools on the way.
            // While music plays it keeps its dyes, fades sooner and swirls tighter, or the sky turns to a pale mush.
            temper(ink = lasts + (1.05f - lasts) * play, speed = 3.2f - 1.7f * play, swirl = 5f + (2f + 5f * full) * play, lift = 60f * play * (.4f + .6f * full))
            cool(.28f * (1f - play))
        }
        if (!frame.full) return
        tsunami.move()
        if (play < .02f) return
        fountains(play)
        whirls(y, play)
        draw(y, play)
        if (music.kick > 0f) kick(music.kick, y)
        if (music.snare > .05f) snare(music.snare, y)
        if (music.hat > .05f) hats(music.hat)
        if (music.drop > 0f) drop(music.drop, y)
    }

    /** Follows the album's colours, each pulled away from grey and as bright as the others. */
    private fun dye() {
        val song = worlds.song
        for ((k, from) in arrayOf(song.a, song.b, song.c).withIndex()) {
            val most = max(from[0], max(from[1], from[2])).coerceAtLeast(.02f)
            val least = min(from[0], min(from[1], from[2]))
            val colourful = (most - least) / most
            // A grey has no colour to make vivid: the stage's own stands in for it.
            val own = OWN[k]
            val grey = (1f - colourful / .22f).coerceIn(0f, 1f)
            val stretch = 1f / max(.18f, most - least)
            for (c in 0 until 3) {
                val vivid = ((from[c] - least) * stretch).coerceIn(0f, 1f) * .92f + .06f
                val stand = if (c == 0) own.red else if (c == 1) own.green else own.blue
                dyes[k][c] += (vivid + (stand - vivid) * grey - dyes[k][c]) * min(1f, frame.seconds * 1.5f)
            }
        }
    }

    /** The [k]th dye as the dance has turned them: a copy, as the gas's thread reads it while the album's go on changing. */
    private fun dye(k: Int): FloatArray = dyes[(k + turned) % 3].copyOf()

    /** The bands as fountains along the console's edge, the lowest in the middle and the highest at the sides, each side as loud as its speaker. */
    private fun fountains(play: Float) {
        val seconds = frame.seconds
        // For each its place, its push up and across, its light in three colours and its width. New each frame, as the gas's thread reads it later.
        val jets = FloatArray(JETS * JET_HOLDS)
        val dyes = Array(3) { dye(it) }
        for (i in 0 until JETS) {
            val side = if (i % 2 == 0) -1f else 1f
            val band = i / 2
            val loud = music.bands[band] * (1f + side * music.pan[band]).coerceIn(0f, 1.4f) * play
            val hit = music.ear.hit[band].coerceIn(0f, 1f)
            // Only what stands over the band's middle shoots up, so a steady sound leaves the sky dark.
            val over = ((loud - .22f) / .78f).coerceIn(0f, 1f)
            val hard = over * over * (.6f + .4f * music.intensity) + .5f * hit * loud
            val t = band / 7f
            val a = if (t < .5f) dyes[0] else dyes[1]
            val b = if (t < .5f) dyes[1] else dyes[2]
            val f = if (t < .5f) t * 2f else t * 2f - 1f
            val o = i * JET_HOLDS
            val sway = sin(frame.clock * (.7 + .13 * band) + i * 1.9).toFloat()
            jets[o] = STAR_X + side * (58f + 80f * band) + 14f * sway
            jets[o + 1] = SEAM
            jets[o + 2] = -seconds * hard * (JET_LOW - (JET_LOW - JET_HIGH) * t)
            // The middle ones lean out round the star, and all sway a little.
            jets[o + 3] = -jets[o + 2] * (side * (.34f - .30f * t) + .16f * sway)
            val light = seconds * hard * JET_LIGHT
            for (c in 0 until 3) jets[o + 4 + c] = (a[c] + (b[c] - a[c]) * f) * light
            jets[o + 7] = 30f - 12f * t
        }
        tell { for (o in jets.indices step JET_HOLDS) if (jets[o + 2] != 0f) push(jets[o], jets[o + 1], jets[o + 3], jets[o + 2], jets[o + 7], jets[o + 4], jets[o + 5], jets[o + 6]) }
    }

    /** Two whirls go round the star and curl the gas, faster the fuller the voice; they keep step with the beat where it is sure. */
    private fun whirls(y: Float, play: Float) {
        val seconds = frame.seconds
        whirl += (music.ear.voice * play - whirl) * min(1f, seconds * 3f)
        val turn = if (music.ear.sure > .4f) music.ear.tempo * TAU / 8 else .9f
        round = (round + seconds * turn * (.45f + .9f * whirl)) % TAU
        if (whirl < .03f) return
        for (k in 0..1) {
            val angle = round + k * PI.toFloat()
            val x = STAR_X + cos(angle) * 285f
            val at = y + 6f + sin(angle) * 92f
            val spin = (if (k == 0) 1f else -1f) * seconds * 2_300f * whirl
            val pull = seconds * 420f * whirl
            val light = seconds * 1.4f * whirl
            val color = dye(1 + k)
            tell {
                well(x, at, pull, spin, 74f)
                push(x, at, 0f, 0f, 26f, color[0] * light, color[1] * light, color[2] * light)
            }
        }
    }

    /** What the sky draws in towards the star: a breath before each beat, and all of it while the bass is away. */
    private fun draw(y: Float, play: Float) {
        val seconds = frame.seconds
        val ear = music.ear
        val pull = seconds * play * (520f * music.breath * (.4f + .6f * music.intensity) + 620f * ear.lull + 900f * ear.build)
        val spin = seconds * play * (500f * ear.lull + 1_300f * ear.build)
        if (pull + spin <= .5f) return
        tell { well(STAR_X, y, pull, spin, 330f) }
    }

    /** A bass drum: a front that bends the sky, and the gas thrown the way this [figure] throws it. */
    private fun kick(hard: Float, y: Float) {
        music.front(STAR_X, y, 15f + 25f * hard)
        sea.heave(.22f + .5f * hard)
        // The hardest hits of a full part also send a roller across, from the side the last one did not.
        if (hard > .85f && music.intensity > .6f) tsunami.roll(if (figure % 2 == 0) -1f else 1f, hard, dye(1), FOAM)
        val color = dye(0)
        val light = .26f + .56f * hard
        val speed = 420f + 900f * hard
        val turn = round
        when (figure) {
            0 -> tell { ring(STAR_X, y, 165f, 48f, speed, color[0] * light, color[1] * light, color[2] * light) }
            // From both whirls at once, so the two rings meet over the star.
            1 -> for (k in 0..1) {
                val x = STAR_X + (if (k == 0) -1 else 1) * 330f
                val dye = dye(k)
                tell { ring(x, y + 20f, 60f, 50f, speed, dye[0] * light, dye[1] * light, dye[2] * light) }
                music.front(x, y + 20f, 12f * hard)
            }
            // A pinwheel: six arms thrown off the star's rim, all leaning one way.
            2 -> tell {
                for (k in 0 until 6) {
                    val angle = turn + k * TAU / 6
                    val dx = cos(angle)
                    val dy = sin(angle)
                    push(STAR_X + dx * 150f, y + dy * 150f, (dx * .7f - dy) * speed * 1.2f, (dy * .7f + dx) * speed * 1.2f, 32f, color[0] * light, color[1] * light, color[2] * light)
                }
            }
            // Two plumes from under the star, one to each side, over the top of everything.
            else -> tell {
                for (side in -1..1 step 2) push(STAR_X + side * 120f, SEAM, side * speed * .75f, -speed * 1.5f, 44f, color[0] * light, color[1] * light, color[2] * light)
                ring(STAR_X, y, 160f, 34f, speed * .5f, color[0] * light * .5f, color[1] * light * .5f, color[2] * light * .5f)
            }
        }
        if (--left > 0) return
        left = KICKS_A_FIGURE
        figure = (figure + 1) % FIGURES
        turned = (turned + 1) % 3
    }

    /** A snare or a clap: streams from two sides that meet at the star, from other sides each time. */
    private fun snare(hard: Float, y: Float) {
        snares++
        sea.strike(if (snares % 2 == 0) .5f else -.5f, .3f + .6f * hard, .22f)
        val color = dye(1)
        val light = .22f + .50f * hard
        val speed = 700f + 1_250f * hard
        val lean = SNARES[snares % SNARES.size]
        tell {
            for (side in -1..1 step 2) {
                val dx = cos(lean) * side
                val dy = sin(lean) * side
                push(STAR_X + dx * 400f, (y + dy * 190f).coerceIn(12f, SEAM), -dx * speed, -dy * speed * .6f, 38f, color[0] * light, color[1] * light, color[2] * light)
            }
        }
    }

    /** The hats: motes the gas carries off, thrown from the side they sound from. */
    private fun hats(hard: Float) {
        val color = dye(2)
        val x = hatsAt(music.pan[7], frame.random.nextFloat())
        val up = frame.random.nextFloat()
        val count = (10 + 26 * hard).toInt()
        tell { spray(x, 30f + 250f * up, (STAR_X - x) * .35f, -60f, 230f, count, 1.7f, 2.1f, .45f + .55f * color[0], .45f + .55f * color[1], .45f + .55f * color[2]) }
    }

    /** The bass is back: everything the lull drew in goes out at once, in every colour. */
    private fun drop(hard: Float, y: Float) {
        turned = (turned + 1) % 3
        left = KICKS_A_FIGURE
        figure = 0
        music.front(STAR_X, y, 70f * hard)
        tsunami.rise((.45f + .55f * hard).coerceAtMost(1f), dye(0), dye(2), FOAM)
        val dyes = Array(3) { dye(it) }
        tell {
            burst(STAR_X, y, 1_500f + 1_300f * hard, 420f)
            for (k in 0 until 3) ring(STAR_X, y, 160f + 80f * k, 52f, 900f * hard, dyes[k][0] * .6f, dyes[k][1] * .6f, dyes[k][2] * .6f)
            for (k in 0 until 12) {
                val angle = k * TAU / 12
                spray(STAR_X + cos(angle) * 150f, y + sin(angle) * 150f, cos(angle) * 760f, sin(angle) * 760f, 260f, 26, 2.4f, 1.8f, .5f + .5f * dyes[k % 3][0], .5f + .5f * dyes[k % 3][1], .5f + .5f * dyes[k % 3][2])
            }
        }
    }

    private companion object {
        /** A fountain for each band on each side, and how many floats each takes. */
        const val JETS = 16
        const val JET_HOLDS = 8

        /** How hard a fountain pushes at its fullest, the lowest band's and the highest's, in pixels a second each second, and how much light it gives. */
        const val JET_LOW = 10_500f
        const val JET_HIGH = 6_500f
        const val JET_LIGHT = 5.6f

        /** The ways a drum throws the gas, and how many kicks each has: about eight bars. */
        const val FIGURES = 4
        const val KICKS_A_FIGURE = 16

        /** The ways two snare streams meet, in radians off level. */
        val SNARES = floatArrayOf(0f, .5f, -.5f, .95f, -.95f)

        /** The crests' foam: near white, a little blue. */
        val FOAM = floatArrayOf(.80f, .92f, 1f)

        /** What stands in for an album with no colour of its own. */
        val OWN = arrayOf(CYAN, Color(0xFFFF5AC8), MINT)
    }
}

/** Where across the sky the hats throw their motes, for a [pan] of -1 to 1 and a [chance] of 0 to 1: near the side they sound from, and never past the screen's edge, where the gas would drop them. */
internal fun hatsAt(pan: Float, chance: Float): Float {
    val stray = .8f - .5f * abs(pan)
    return STAR_X + 560f * (.6f * pan + stray * (2f * chance - 1f))
}
