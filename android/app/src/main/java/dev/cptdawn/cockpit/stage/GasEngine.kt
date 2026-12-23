package dev.cptdawn.cockpit.stage

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReference

/**
 * Runs the [Gas] on a thread of its own, which shares each step among the cores the drawing leaves idle: the drawing thread
 * [turn]s it once a frame, after it has [tell]ed what pushes the gas, then points its programs at the
 * newest state's [drift], [speed], [ink] and [folds]. It steps only while frames come, so a resting stage rests it too.
 *
 * The state passes between the two threads as one of three [Page]s: the gas writes one, the drawing
 * reads another, and the third, the newest whole one, changes hands. So neither ever waits for the
 * other. The flow lies on a grid of [wide] by [high] cells, and how thick the light is on four times as many each way.
 */
internal class GasEngine(wide: Int = 320, high: Int = 200) : AutoCloseable {
    private val gas = Gas(wide, high)
    private val lock = Object()

    /** What pushes the gas next, in the order it was told. */
    private var told = ArrayList<Gas.() -> Unit>()

    /** The time that has passed in all, how much of it is due since the gas's last step, and how much makes a step due. */
    private var passed = 0.0
    private var due = 0f
    private var step = stepAt(30)
    private var closed = false

    /** The page the gas writes, the newest whole one, and the one the drawing reads. */
    private var written = Page(gas)
    private val newest = AtomicReference(Page(gas))
    private var read = Page(gas)

    private lateinit var drift: Pool
    private lateinit var speed: Pool
    private lateinit var ink: Pool
    private lateinit var folds: Pool

    /** How long ago the state now shown was, in seconds: what draws a mote moves it on by this, so it does not halt between two steps. */
    var since = 0f
        private set

    /** The motes of the state now shown, how many there are, and a number that changes with them. */
    val motes: ByteBuffer get() = read.motes
    val moteCount: Int get() = read.moteCount
    val state: Long get() = read.number

    /** The light each drain swallowed on the way to that state (see [Gas.drunk]). */
    val drunk: FloatArray get() = read.drunk

    init {
        Thread(::run, "cockpit-gas").apply {
            isDaemon = true
            start()
        }
    }

    /** Tells the gas to do [act] before its next step; false when so much waits already that this is dropped. */
    fun tell(act: Gas.() -> Unit): Boolean = synchronized(lock) { !closed && told.size < MOST_TOLD && told.add(act) }

    /**
     * Lets [seconds] pass, with [rate] steps in each: 30 or 10. It also takes the newest state there
     * is, for the whole frame. Call it once a frame, before anything of the gas is drawn.
     */
    fun turn(seconds: Float, rate: Int) {
        val now = synchronized(lock) {
            step = stepAt(rate)
            passed += seconds
            due += seconds
            if (due >= step) lock.notifyAll()
            passed
        }
        if (newest.get().fresh) {
            read.fresh = false
            read = newest.getAndSet(read)
        }
        since = (now - read.made).toFloat().coerceIn(0f, MOST_SINCE)
    }

    private fun run() {
        var acts = ArrayList<Gas.() -> Unit>()
        var number = 0L
        while (true) {
            var seconds = 0f
            var now = 0.0
            val over = synchronized(lock) {
                while (due < step && !closed) lock.wait()
                val next = told
                told = acts
                acts = next
                seconds = due
                due = 0f
                now = passed
                closed
            }
            if (over) break
            for (act in acts) gas.act()
            acts.clear()
            gas.step(seconds)
            val page = written
            page.moteCount = gas.pack(page.drift, page.speed, page.ink, page.folds, page.motes)
            gas.drunk(page.drunk)
            page.made = now
            page.number = ++number
            page.fresh = true
            written = newest.getAndSet(page)
        }
        gas.close()
    }

    /** Ends the gas and its thread, once the step it is in is done. What was last shown can still be drawn. */
    override fun close() = synchronized(lock) {
        closed = true
        told.clear()
        lock.notifyAll()
    }

    /** Makes the textures, in a new drawing context. */
    fun open() {
        drift = Pool(gas.wide, gas.high, GLES30.GL_RG16F, GLES30.GL_RG, GLES30.GL_HALF_FLOAT)
        speed = Pool(BENT_WIDE + 1, BENT_HIGH + 1, GLES30.GL_RG16F, GLES30.GL_RG, GLES30.GL_HALF_FLOAT)
        ink = Pool(gas.wide, gas.high, GLES30.GL_RGB10_A2, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_INT_2_10_10_10_REV)
        folds = Pool(gas.fineWide, gas.fineHigh, GLES30.GL_R8, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE)
    }

    /** Points [program], which is in use, at the drift on texture [unit]. A new state goes to the GPU the first time a program asks for it. */
    fun drift(program: Program, unit: Int) = drift.show(program, "u_drift", unit, read.drift, read.number)

    /** The same for how fast the gas goes. */
    fun speed(program: Program, unit: Int) = speed.show(program, "u_speed", unit, read.speed, read.number)

    /** The same for the light's colour. */
    fun ink(program: Program, unit: Int) = ink.show(program, "u_ink", unit, read.ink, read.number)

    /** The same for how bright the light looks with its folds, over the upper half of the design. */
    fun folds(program: Program, unit: Int) = folds.show(program, "u_folds", unit, read.folds, read.number)

    /** A texture of [wide] by [high] texels that a part of the state is poured into. */
    private class Pool(private val wide: Int, private val high: Int, kept: Int, private val format: Int, private val type: Int) {
        private val texture = newTexture(GLES30.GL_LINEAR, GLES30.GL_CLAMP_TO_EDGE)

        /** The number of the page it holds. */
        private var poured = NONE

        init {
            GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, kept, wide, high)
        }

        /** Points [name] of [program] at it on texture [unit], once it holds [part] of page [number]. */
        fun show(program: Program, name: String, unit: Int, part: ByteBuffer, number: Long) {
            program.texture(name, unit, texture)
            if (poured == number) return
            // A row of bytes need not come out at four.
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
            GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, wide, high, format, type, part)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
            poured = number
        }
    }

    /** One state of the gas, packed as the GPU keeps it. Only the thread that holds it touches it. */
    private class Page(gas: Gas) {
        val drift = bytes(gas.wide * gas.high * 4)
        val speed = bytes((BENT_WIDE + 1) * (BENT_HIGH + 1) * 4)
        val ink = bytes(gas.wide * gas.high * 4)
        val folds = bytes(gas.fineWide * gas.fineHigh)
        val motes = bytes(Gas.MOST_MOTES * Gas.MOTE_BYTES)
        var moteCount = 0

        /** What each drain swallowed, three colours each. */
        val drunk = FloatArray(MOST_DRAINS * 3)

        /** When it was made, by the time that had passed, which state it is, and whether the drawing has yet to see it. */
        var made = 0.0
        var number = 0L
        @Volatile
        var fresh = false

        private fun bytes(size: Int) = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())
    }

    private companion object {
        /** As many drains as there are fans to be one. */
        const val MOST_DRAINS = 2

        /** So a stalled gas never hoards pushes. */
        const val MOST_TOLD = 256

        /** No page has this number. */
        const val NONE = -1L

        /** The furthest a state is moved on, in seconds: past it the gas has stalled, and what it holds had better stand still. */
        const val MOST_SINCE = .1f

        /** What makes a step due at [rate] steps a second: a shade under a step, so frames that come a little early do not put it off by a whole one. */
        fun stepAt(rate: Int): Float = 1f / rate - .004f
    }
}
