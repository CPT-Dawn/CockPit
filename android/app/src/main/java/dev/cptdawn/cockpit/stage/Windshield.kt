package dev.cptdawn.cockpit.stage

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import dev.cptdawn.cockpit.panel.loadColor
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Which side of the star a stream lies on: -1 for the left, 1 for the right. */
internal val Stream.side: Float get() = if (fromLeft) -1f else 1f

/** How far under the star's heart a stream runs: in above, out below, both behind the worlds and clear of the panels' words. */
internal val Stream.lane: Float get() = if (inward) -38f else 30f

/**
 * The full view's open sky: the flight through the stars, what a finger, a core or the hour sends
 * across it, and the bytes on their way. The shooting stars and a touch's ripples cross Standby's
 * sky too.
 */
internal class Windshield(private val frame: Frame, private val stage: Stage, private val gas: GasEngine, private val music: Music, private val worlds: Worlds) {
    class Meteor(val color: Color, val x: Float, val y: Float, val dx: Float, val dy: Float, val born: Double, val strength: Float) {
        /** How far through its flight it is at [clock], 0 to 1. */
        fun age(clock: Double): Float = ((clock - born) / METEOR_SECONDS).toFloat()

        /** The share of its way it has flown at that [age]. */
        fun gone(age: Float): Float = age * age * (3 - 2 * age) * .35f + age * .65f
    }

    private class Ripple(val x: Float, val y: Float, val born: Double)

    /** A loop of plasma thrown up from the star's limb where a core's load leapt, [strength] by how far. */
    private class Flare(val angle: Float, val color: Color, val strength: Float, val lean: Float, val born: Double)

    private val flares = ArrayList<Flare>()

    /** Each core's load as it was a moment ago: it follows slowly, so a leap stands out from it. */
    private val settled = FloatArray(64) { 1f }

    val meteors = ArrayList<Meteor>()
    private val ripples = ArrayList<Ripple>()
    private var nextMeteor = 0.0
    private var nextStray = 40.0

    /** How far each stream's particles have travelled. */
    private val travelled = FloatArray(4)

    /** A star the ship flies past: where it lies across the way ahead, how far off, and its own size and flicker. */
    private class Star(var x: Float, var y: Float, var far: Float, val size: Float, val phase: Float, val rate: Float)

    private val ahead = Array(230) { Star(frame.random.nextFloat() * 2 - 1, frame.random.nextFloat() * 1.5f - .75f, .1f + .9f * frame.random.nextFloat(), .35f + frame.random.nextFloat() * frame.random.nextFloat() * 1.1f, frame.random.nextFloat(), .3f + frame.random.nextFloat() * .9f) }

    /** How hard the ship's engines (the fans at Max) push, 0 to 1. */
    private var thrust = 0f

    /** How far down the full view's sky reaches. */
    private val foot = 350f

    /** Follows the fans: at Max the engines push. */
    fun engines() {
        thrust += ((if (frame.set.nodes.any { (it.node as? Rotor)?.max == true }) 1f else 0f) - thrust) * min(1f, frame.seconds * .9f)
    }

    /** The shooting stars and a touch's ripples. */
    fun lights() {
        val behind = frame.behind
        val since = frame.since
        while (true) {
            val light = stage.light(meteorToo = frame.clock >= nextMeteor && since > IGNITION) ?: break
            if (light.meteor) {
                meteors += meteor(light.color, 1f)
                nextMeteor = frame.clock + .7
            } else {
                ripples += Ripple(light.x, light.y, frame.clock)
            }
        }
        // Now and then one that nobody sent, faint.
        if (frame.clock > nextStray) {
            if (since > IGNITION) meteors += meteor(INK, .45f)
            nextStray = frame.clock + 45 + frame.random.nextFloat() * 90
        }
        meteors.removeAll { frame.clock - it.born > METEOR_SECONDS }
        for (m in meteors) {
            val t = m.age(frame.clock)
            val gone = m.gone(t)
            val x = m.x + m.dx * gone
            val y = m.y + m.dy * gone
            val length = sqrt(m.dx * m.dx + m.dy * m.dy)
            val tail = min(gone * length, 210f * (1f - .5f * t))
            val ux = m.dx / length
            val uy = m.dy / length
            val light = m.strength * min(1f, t * 8f) * (1f - t * t)
            behind.box(x - ux * tail / 2, y - uy * tail / 2, tail / 2, 1.1f, 1.1f, m.color, 0f, mix(m.color, INK, .5f), light, angle = atan2(uy, ux), add = 1f, glow = 1.6f)
            behind.spark(x, y, 11f, mix(m.color, INK, .6f), light, glow = 1.8f)
        }
        ripples.removeAll { frame.clock - it.born > RIPPLE_SECONDS }
        for (r in ripples) {
            val t = ((frame.clock - r.born) / RIPPLE_SECONDS).toFloat()
            val reach = 14f + 190f * eased(t)
            behind.box(r.x, r.y, reach, reach, reach, MINT, .30f * (1f - t) * (1f - t), stroke = 1.2f, soft = 16f, add = 1f, glow = .8f)
        }
    }

    /**
     * The stars ahead, flying by: each comes out of the distance round the eclipse and passes the
     * screen's edge, slowly at rest. With the fans at Max it goes to warp, and each draws out into the way it came.
     */
    fun flight() {
        val seconds = frame.seconds
        val since = frame.since
        val beat = music.beat
        val behind = frame.behind
        val hush = frame.hush
        // Lighting up, the ship drops out of warp.
        val arriving = (1f - since / 2.6f).coerceIn(0f, 1f).let { it * it }
        // A drop throws it into warp too, and the fuller the song the faster it cruises.
        val warp = max(max(thrust, arriving), music.surge)
        val pace = .011f + .30f * warp + .05f * beat + .06f * music.intensity + .5f * music.surge * music.surge
        val shutter = .004f + .085f * warp
        for (star in ahead) {
            star.far -= pace * seconds
            val sx = STAR_X + star.x / star.far * 640f
            val sy = frame.starY + star.y / star.far * 400f
            if (star.far < .06f || sx < -30f || sx > WIDE + 30f || sy < -30f || sy > foot + 30f) {
                // Gone past: another comes up far ahead.
                star.x = frame.random.nextFloat() * 2 - 1
                star.y = frame.random.nextFloat() * 1.5f - .75f
                star.far = 1f
                continue
            }
            val dx = sx - STAR_X
            val dy = sy - frame.starY
            val r = max(1f, sqrt(dx * dx + dy * dy))
            // None before the eclipse, and each lights as the front passes it.
            if (r < 128f || r > since * FRONT || sy > foot) continue
            val back = star.far / (star.far + shutter)
            val long = min(r * (1f - back), 150f) / 2
            val near = 1f - star.far
            val twinkle = .5f + .5f * sin(frame.clock * star.rate + star.phase * 40).toFloat()
            val light = min(1f, near * 5f) * (.25f + .45f * near + .30f * twinkle * (1f - warp)) * (1f - .4f * warp) * min(1f, star.size + .3f) * min(1f, (r - 128f) / 60f) * hush.at(sx, sy) * hush.at(sx - dx / r * long * 2, sy - dy / r * long * 2)
            if (light < .02f) continue
            val color = if (star.phase > .7f) ICE else if (star.phase < .12f) EMBER else INK
            val tail = mix(color, if (star.phase > .5f) VIOLET else CYAN, .75f * warp)
            behind.box(
                sx - dx / r * long + frame.set.shiftX, sy - dy / r * long + frame.set.shiftY, .5f + long, .4f + .5f * near * star.size, .8f,
                tail, light * (1f - warp), color, light, soft = 1.4f + star.size * (.8f + 1.6f * near), angle = atan2(dy, dx), add = 1f, glow = if (star.size * near > .5f) .8f else 0f,
            )
        }
    }

    /** A finger resting on the open sky: where, for how long, and how far it has wound its well up, 0 to 1. */
    private var holdX = 0f
    private var holdY = 0f
    private var heldFor = 0f

    /**
     * A finger that rests on the open sky opens a well there: the gas spirals into it and light
     * gathers, the longer the more. Lifted, it lets go of all it drew in at once.
     */
    fun hold() {
        val seconds = frame.seconds
        val front = frame.front
        val finger = stage.finger
        if (finger != null && finger.y < foot) {
            val moved = heldFor > 0f && abs(finger.x - holdX) + abs(finger.y - holdY) > 46f
            val follows = if (heldFor == 0f) 1f else min(1f, seconds * 12f)
            holdX += (finger.x - holdX) * follows
            holdY += (finger.y - holdY) * follows
            heldFor = if (moved) .001f else heldFor + seconds
        } else if (heldFor > 0f) {
            burstWell()
        }
        val wound = wound()
        if (wound > 0f) {
            val x = holdX
            val y = holdY
            gas.tell { well(x, y, seconds * (500f + 900f * wound), seconds * (700f + 1_500f * wound), 80f + 110f * wound) }
            front.spark(x, y, 26f + 40f * wound, mix(CYAN, VIOLET, wound), .35f + .4f * wound, glow = 1.6f)
            front.dot(x, y, 7f + 9f * wound, Color(0xFF02040A), wound)
            front.box(x, y, 8f + 10f * wound, 8f + 10f * wound, 40f, mix(INK, ICE, .5f), .9f * wound, stroke = 1.4f, glow = 1.6f)
            for (i in 0 until 42) {
                // Sparks fall in, faster the nearer they come.
                val t = ((frame.clock * (.45 + .35 * wound) + i * .618034) % 1.0).toFloat()
                val r = 12f + (60f + 70f * wound) * (1f - t) * (1f - t * .35f)
                val angle = ((i % 3) * TAU / 3 + frame.clock * 1.9 + t * t * 5.0).toFloat()
                front.box(x + cos(angle) * r, y + sin(angle) * r * .82f, 2f + 5f * t, .7f, .7f, mix(VIOLET, CYAN, t), 0f, INK, min(1f, t * 4f) * (1f - t * .5f) * wound, soft = 2f, angle = angle + TAU / 4 + .5f, add = 1f, glow = 1f)
            }
        }
        val age = ((frame.clock - novaAt) / 1.1).toFloat()
        if (age < 1f) {
            val left = (1f - age) * (1f - age) * nova
            front.box(novaX, novaY, 90f * eased(age) + 10f, .5f, .5f, INK, .7f * left, soft = 12f, add = 1f, glow = 1.2f)
            front.spark(novaX, novaY, 50f + 90f * eased(age) * nova, mix(ICE, VIOLET, min(1f, age * 2.5f)), .5f * left, glow = 1.1f)
        }
    }

    /** Lets go of all the well drew in, and forgets the finger. */
    private fun burstWell() {
        val wound = wound()
        heldFor = 0f
        if (wound <= 0f) return
        val x = holdX
        val y = holdY
        gas.tell {
            burst(x, y, 700f + 2_300f * wound, 90f + 190f * wound)
            push(x, y, 0f, 0f, 40f + 50f * wound, .45f * wound, .40f * wound, .80f * wound)
        }
        ripples += Ripple(x, y, frame.clock)
        novaAt = frame.clock
        novaX = x
        novaY = y
        nova = wound
    }

    /** Forgets the finger: its view has gone. */
    fun letGo() {
        heldFor = 0f
    }

    /** How far the well has wound up: a tap opens none. */
    private fun wound(): Float = ((heldFor - .3f) / 2.2f).coerceIn(0f, 1f).let { if (it <= 0f) 0f else .15f + .85f * eased(it) }

    /** The flash the last well left as it burst: how strong it was, when and where. */
    private var nova = 0f
    private var novaAt = -10.0
    private var novaX = 0f
    private var novaY = 0f

    /** The last hour the clock struck, and when: a front of light runs out from the star, and over Standby a comet crosses. */
    private var struck = -1
    var struckAt = -1_000.0
        private set

    fun strike() {
        val hour = frame.set.hour.toInt()
        if (hour == struck) return
        if (struck >= 0 && (hour - struck + 24) % 24 == 1 && frame.clock - frame.shownAt > IGNITION) {
            struckAt = frame.clock
            if (frame.full) {
                val y = frame.starY
                gas.tell { burst(STAR_X, y, 1_300f, 420f) }
                for (k in 0 until 3) flares += Flare(frame.random.nextFloat() * TAU, loadColor(max(frame.energy, .4f)), 1f, frame.random.nextFloat() * 2 - 1, frame.clock + k * .25)
            }
        }
        struck = hour
    }

    private fun meteor(color: Color, strength: Float): Meteor {
        val right = frame.random.nextBoolean()
        val x = if (right) 60f + frame.random.nextFloat() * 420f else 800f + frame.random.nextFloat() * 420f
        val y = 10f + frame.random.nextFloat() * 90f
        val far = 380f + frame.random.nextFloat() * 260f
        val fall = .28f + frame.random.nextFloat() * .30f
        return Meteor(color, x, y, if (right) far else -far, far * fall, frame.clock, strength)
    }

    /** Throws up a loop of plasma wherever a core's load leaps, and draws those still in flight. */
    fun flares(node: Eclipse, at: Rect) {
        val seconds = frame.seconds
        val cores = worlds.cores
        val front = frame.front
        val n = worlds.coreCount.toInt()
        for (i in 0 until n) {
            val leap = cores[i] - settled[i]
            settled[i] += leap * min(1f, seconds * if (leap > 0f) .5f else 4f)
            if (leap <= LEAP || flares.size >= MOST_FLARES || frame.clock - frame.shownAt <= IGNITION) continue
            val flare = Flare(angleAt((i + .5f) / n), loadColor(cores[i]), min(1f, leap * 1.3f), frame.random.nextFloat() * 2 - 1, frame.clock)
            flares += flare
            settled[i] = cores[i]
            // The loop throws its plasma out into the sky.
            val dx = cos(flare.angle)
            val dy = sin(flare.angle)
            val x = at.center.x + dx * 112f
            val y = at.center.y + dy * 112f
            gas.tell { push(x, y, dx * 520f * flare.strength, dy * 520f * flare.strength, 30f, flare.color.red * .8f, flare.color.green * .8f, flare.color.blue * .8f) }
        }
        flares.removeAll { frame.clock - it.born > FLARE_SECONDS }
        for (flare in flares) {
            if (frame.clock < flare.born) continue
            val t = ((frame.clock - flare.born) / FLARE_SECONDS).toFloat()
            val height = (34f + 44f * flare.strength) * eased(t * 1.6f)
            val halfAngle = .10f + .13f * flare.strength
            val light = .7f * flare.strength * min(1f, t * 9f) * (1f - t) * (1f - t)
            // The loop rises, then breaks at its top and rains back down both its sides.
            for (k in 0 until FLARE_BEADS) {
                val along = (k + .5f) / FLARE_BEADS
                val rise = sin(along * PI).toFloat()
                if (rise > 1.35f - .75f * t) continue
                val angle = flare.angle + (along - .5f) * 2 * halfAngle + flare.lean * .10f * rise
                val r = node.disc + height * rise
                val slope = angle + TAU / 4 - (cos(along * PI) * height / (node.disc * halfAngle * 2) * 1.2f).toFloat().coerceIn(-1.45f, 1.45f)
                front.box(
                    at.center.x + cos(angle) * r, at.center.y + sin(angle) * r, 3.6f, .9f, .9f,
                    flare.color, light, mix(flare.color, INK, .55f), light, soft = 3f, angle = slope, add = 1f, glow = .4f,
                )
            }
        }
    }

    /** The rim between the windshield and the console: a line that catches the star's light most right under it. */
    fun shield() {
        val front = frame.front
        val power = frame.power
        val y = 358.5f + frame.set.shiftY
        val light = loadColor(frame.energy)
        val reach = 616f * power
        front.box(STAR_X - reach / 2, y, reach / 2, .7f, .7f, SLATE, 0f, light, .55f, glow = .4f)
        front.box(STAR_X + reach / 2, y, reach / 2, .7f, .7f, light, .55f, SLATE, 0f, glow = .4f)
        front.box(STAR_X, y, 70f, .9f, .9f, light, .35f + .15f * frame.energy, soft = 9f, add = 1f, glow = .4f)
    }

    /** A stream's particles along a curve between the screen's edge and the star. */
    fun stream(node: Stream) {
        val seconds = frame.seconds
        val power = frame.power
        val behind = frame.behind
        val hush = frame.hush
        val full = flow(node.rate.value)
        val slot = (if (node.fromLeft) 0 else 2) + if (node.inward) 0 else 1
        travelled[slot] = (travelled[slot] + seconds * (.07f + .26f * full)) % 1f
        if (full <= 0f) return
        val side = node.side
        val lane = node.lane
        val x0 = STAR_X + side * 460f
        val x3 = STAR_X + side * 84f
        val count = (9 + 38 * full).toInt()
        for (i in 0 until count) {
            // A golden step, so however many there are they never bunch.
            val seed = (i * .618034f) % 1f
            val t = (seed + travelled[slot]) % 1f
            val u = if (node.inward) t else 1f - t
            val spread = ((i * .7548777f) % 1f - .5f) * 2f
            val y0 = frame.starY + lane + spread * 30f
            val y3 = frame.starY + lane * .55f + spread * 14f
            val v = 1f - u
            val x = v * v * v * x0 + 3 * v * v * u * (x0 - side * 150f) + 3 * v * u * u * (x3 + side * 130f) + u * u * u * x3
            val y = (v * v * v + 3 * v * v * u) * y0 + (3 * v * u * u + u * u * u) * y3
            val long = (4f + 10f * full) * (.6f + .8f * ((i * .53f) % 1f))
            val shows = min(hush.at(x - long, y), hush.at(x + long, y))
            if (shows <= 0f) continue
            val dx = 3 * v * v * (-side * 150f) + 6 * v * u * (x3 + side * 130f - x0 + side * 150f) + 3 * u * u * (-side * 130f)
            val dy = 6 * v * u * (y3 - y0)
            val alpha = min(1f, min(t, 1f - t) * 7f) * (.28f + .6f * full) * power * (.55f + .45f * ((i * .37f) % 1f)) * shows
            behind.box(x, y, long, .55f + .25f * full, 1.2f, node.color, 0f, mix(node.color, INK, .12f), alpha * .9f, angle = atan2(dy, dx) + if (node.inward) 0f else PI.toFloat(), add = 1f, glow = 1.1f)
        }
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
    }
}
