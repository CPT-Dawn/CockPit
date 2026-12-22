package dev.cptdawn.cockpit.stage

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReference

/**
 * Runs the [Gas] on a thread of its own, on a core the drawing leaves idle: the drawing thread
 * [turn]s it once a frame, after it has [tell]ed what pushes the gas, then points its programs at the
 * newest state's [drift] and [ink]. It steps only while frames come, so a resting stage rests it too.
 *
 * The state passes between the two threads as one of three [Page]s: the gas writes one, the drawing
 * reads another, and the third, the newest whole one, changes hands. So neither ever waits for the
 * other. The light lies on a grid of [wide] by [high] cells, the flow on one [broad] times coarser.
 */
internal class GasEngine(wide: Int = 256, high: Int = 160, broad: Int = 2) : AutoCloseable {
    private val gas = Gas(wide, high, broad)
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

    private var driftTexture = 0
    private var inkTexture = 0

    /** The number of the page each texture holds. */
    private var driftPoured = NONE
    private var inkPoured = NONE

    /** How long ago the state now shown was, in seconds: what draws a mote moves it on by this, so it does not halt between two steps. */
    var since = 0f
        private set

    /** The motes of the state now shown, how many there are, and a number that changes with them. */
    val motes: ByteBuffer get() = read.motes
    val moteCount: Int get() = read.moteCount
    val state: Long get() = read.number

    init {
        Thread(::run, "cockpit-gas").apply {
            isDaemon = true
            start()
        }
    }

    /** Tells the gas to do [act] before its next step; false when so much waits already that this is dropped. */
    fun tell(act: Gas.() -> Unit): Boolean = synchronized(lock) { !closed && told.size < MOST_TOLD && told.add(act) }

    /**
     * Lets [seconds] pass, with [rate] steps in each: 60, 30 or 15. It also takes the newest state there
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
            page.moteCount = gas.pack(page.drift, page.ink, page.motes)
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
        driftTexture = newTexture(GLES30.GL_LINEAR, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RG16F, gas.flowWide, gas.flowHigh)
        inkTexture = newTexture(GLES30.GL_LINEAR, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGB10_A2, gas.wide, gas.high)
        driftPoured = NONE
        inkPoured = NONE
    }

    /** Points [program], which is in use, at the drift on texture [unit]. A new state goes to the GPU the first time a program asks for it. */
    fun drift(program: Program, unit: Int) {
        program.texture("u_drift", unit, driftTexture)
        if (driftPoured == read.number) return
        GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, gas.flowWide, gas.flowHigh, GLES30.GL_RG, GLES30.GL_HALF_FLOAT, read.drift)
        driftPoured = read.number
    }

    /** Points [program], which is in use, at the ink on texture [unit], as [drift] does. */
    fun ink(program: Program, unit: Int) {
        program.texture("u_ink", unit, inkTexture)
        if (inkPoured == read.number) return
        GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, gas.wide, gas.high, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_INT_2_10_10_10_REV, read.ink)
        inkPoured = read.number
    }

    /** One state of the gas, packed as the GPU keeps it. Only the thread that holds it touches it. */
    private class Page(gas: Gas) {
        val drift = bytes(gas.flowWide * gas.flowHigh * 4)
        val ink = bytes(gas.wide * gas.high * 4)
        val motes = bytes(Gas.MOST_MOTES * Gas.MOTE_BYTES)
        var moteCount = 0

        /** When it was made, by the time that had passed, which state it is, and whether the drawing has yet to see it. */
        var made = 0.0
        var number = 0L
        @Volatile
        var fresh = false

        private fun bytes(size: Int) = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())
    }

    private companion object {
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
