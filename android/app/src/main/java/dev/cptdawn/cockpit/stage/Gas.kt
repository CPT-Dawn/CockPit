package dev.cptdawn.cockpit.stage

import java.nio.ByteBuffer

/**
 * The gas the sky is made of: a real flow over the 1280 x 800 of the design. What moves through it
 * pushes it, and it swirls, parts round what is solid and settles by itself. It carries three things
 * along: how far each place has been dragged from home, by which the nebula's clouds are bent,
 * coloured light, and motes.
 *
 * It is solved in native code (`android/gas`), on a grid of [wide] by [high] square cells for the
 * flow and the light's colour. How thick the light lies is kept on [fineWide] by [fineHigh] far finer ones,
 * over the upper half of the design. Positions and speeds come in as design pixels and pixels a second. Not
 * thread-safe, and of no more use once it is [close]d: see [GasEngine].
 */
internal class Gas(wide: Int, high: Int) : AutoCloseable {
    private var gas = NativeGas.make(wide, high)
    val wide = NativeGas.wide(gas)
    val high = NativeGas.high(gas)
    val fineWide = NativeGas.fineWide(gas)
    val fineHigh = NativeGas.fineHigh(gas)

    /** Pushes the gas round ([x], [y]), [reach] wide, by ([vx], [vy]), and lights it by a colour. */
    fun push(x: Float, y: Float, vx: Float, vy: Float, reach: Float, red: Float = 0f, green: Float = 0f, blue: Float = 0f) =
        NativeGas.push(gas, x, y, vx, vy, reach, red, green, blue)

    /** Blows the gas away from ([x], [y]) on every side, hardest at [reach] / 2 from it. */
    fun burst(x: Float, y: Float, speed: Float, reach: Float) = NativeGas.burst(gas, x, y, speed, reach)

    /** Draws the gas in towards ([x], [y]) by [pull] and round it by [spin], both in pixels a second. */
    fun well(x: Float, y: Float, pull: Float, spin: Float, reach: Float) = NativeGas.well(gas, x, y, pull, spin, reach)

    /**
     * Pushes the gas outward by [speed] along a ring round ([x], [y]), and lights it by a colour: a
     * shock's front. It is hardest [radius] from the middle, and nothing [width] nearer or further.
     */
    fun ring(x: Float, y: Float, radius: Float, width: Float, speed: Float, red: Float = 0f, green: Float = 0f, blue: Float = 0f) =
        NativeGas.ring(gas, x, y, radius, width, speed, red, green, blue)

    /**
     * From now on: how long [ink] and [speed] last, in seconds (each falls to a third in that time, and
     * neither lasts beyond 20), how much of the small swirls comes back (0 to 40), and how fast lit gas
     * rises, in pixels a second each second where its three colours come to 1.
     */
    fun temper(ink: Float = INK_LASTS, speed: Float = SPEED_LASTS, swirl: Float = SWIRL, lift: Float = 0f) = NativeGas.temper(gas, ink, speed, swirl, lift)

    /** Sets the star at ([x], [y]), whose light the folds of the gas catch. */
    fun star(x: Float, y: Float) = NativeGas.star(gas, x, y)

    /**
     * Makes round drains, each four floats (x, y, reach, speed), in place of the ones before: the gas goes in over
     * the rim of each at its speed, in pixels a second, comes after from all over the sky, and is gone there.
     */
    fun drains(drains: FloatArray) = NativeGas.drains(gas, drains)

    /** Fills [to] with the light each drain swallowed in the last step, three colours each: over a pixel of it, a second. */
    fun drunk(to: FloatArray) = NativeGas.drunk(gas, to)

    /** From now on the gas's colour cools as it ages, [often] in a second to a third of the way (never for 0): gold turns to rose, and all of it to violet. It stays as bright. */
    fun cool(often: Float) = NativeGas.cool(gas, often)

    /** Makes round bodies solid, each three floats (x, y, radius), in place of the ones before: the gas parts round them. */
    fun bodies(circles: FloatArray) = NativeGas.bodies(gas, circles)

    /**
     * Throws [count] motes from ([x], [y]) at ([vx], [vy]), each a little different and straying from that by up
     * to [spread] pixels a second any way. They last about [life] seconds and are about [size] pixels from the
     * middle to the edge.
     */
    fun spray(x: Float, y: Float, vx: Float, vy: Float, spread: Float, count: Int, life: Float, size: Float, red: Float, green: Float, blue: Float) =
        NativeGas.spray(gas, x, y, vx, vy, spread, count, life, size, red, green, blue)

    /** Keeps [count] motes wandering the whole sky, dim until lit gas or fast gas is round them. There are [MOST_MOTES] at most, thrown ones included. */
    fun wander(count: Int) = NativeGas.wander(gas, count)

    /**
     * Keeps the motes' light off words: [percent] of it shows in each of [wide] by [high] squares, [cell]
     * pixels across, from the top left, and all of it beyond them. Under [floor] they fade out within 30
     * pixels. The array is read when the gas gets to it, so hand over a copy that nothing changes.
     */
    fun shade(percent: ByteArray, wide: Int, high: Int, cell: Float, floor: Float) = NativeGas.shade(gas, percent, wide, high, cell, floor)

    /** Lets [seconds] pass, at most .07. */
    fun step(seconds: Float) = NativeGas.step(gas, seconds)

    /**
     * Writes the state as the GPU keeps it into direct buffers: each cell's [drift] in pixels as two half
     * floats, its [ink]'s square root in ten bits a colour, how fast the gas goes round each corner of [BENT_WIDE] by
     * [BENT_HIGH] squares as [drift] is told, how bright each fine cell's light looks with its [folds], in a byte
     * that is the square root of it up to 6, and the [motes] that show, [MOTE_BYTES] each. Returns how many motes there are.
     */
    fun pack(drift: ByteBuffer, speed: ByteBuffer, ink: ByteBuffer, folds: ByteBuffer, motes: ByteBuffer): Int =
        NativeGas.pack(gas, drift, speed, ink, folds, motes)

    /** Gives its memory back. */
    override fun close() {
        if (gas != 0L) NativeGas.free(gas)
        gas = 0L
    }

    companion object {
        /** How long a light and a push last, in seconds, and how much of the small swirls comes back, unless [temper] says otherwise. */
        const val INK_LASTS = 3.4f
        const val SPEED_LASTS = 3.2f
        const val SWIRL = 5f

        /** The most motes there are at once, and what one takes: its place, its streak and its size as floats, then its colour. */
        const val MOST_MOTES = 3_000
        const val MOTE_BYTES = 24
    }
}

/** What `android/gas/src/face.rs` answers. The library is loaded when the first gas is made, so the JVM tests need none. */
private object NativeGas {
    init {
        System.loadLibrary("cockpit_gas")
    }

    external fun make(wide: Int, high: Int): Long
    external fun free(gas: Long)
    external fun wide(gas: Long): Int
    external fun high(gas: Long): Int
    external fun fineWide(gas: Long): Int
    external fun fineHigh(gas: Long): Int
    external fun star(gas: Long, x: Float, y: Float)
    external fun push(gas: Long, x: Float, y: Float, vx: Float, vy: Float, reach: Float, red: Float, green: Float, blue: Float)
    external fun burst(gas: Long, x: Float, y: Float, speed: Float, reach: Float)
    external fun well(gas: Long, x: Float, y: Float, pull: Float, spin: Float, reach: Float)
    external fun ring(gas: Long, x: Float, y: Float, radius: Float, width: Float, speed: Float, red: Float, green: Float, blue: Float)
    external fun temper(gas: Long, ink: Float, speed: Float, swirl: Float, lift: Float)
    external fun bodies(gas: Long, circles: FloatArray)
    external fun drains(gas: Long, drains: FloatArray)
    external fun drunk(gas: Long, to: FloatArray)
    external fun cool(gas: Long, often: Float)
    external fun spray(gas: Long, x: Float, y: Float, vx: Float, vy: Float, spread: Float, motes: Int, life: Float, size: Float, red: Float, green: Float, blue: Float)
    external fun wander(gas: Long, motes: Int)
    external fun shade(gas: Long, percent: ByteArray, wide: Int, high: Int, cell: Float, floor: Float)
    external fun step(gas: Long, seconds: Float)
    external fun pack(gas: Long, drift: ByteBuffer, speed: ByteBuffer, ink: ByteBuffer, folds: ByteBuffer, motes: ByteBuffer): Int
}
