package dev.cptdawn.cockpit.stage

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * Runs the [Gas] on a thread of its own, on a core the drawing leaves idle: the drawing thread
 * [turn]s it once a frame with what pushes the gas, and [pour]s the newest state into its textures.
 * It steps thirty times a second at most, and only while frames come, so a resting stage rests it too.
 */
internal class GasEngine {
    private val gas = Gas()
    private val lock = Object()

    /** What pushes the gas next, in the order it was told; and the time that has passed since its last step. */
    private var told = ArrayList<Gas.() -> Unit>()
    private var due = 0f

    private val drift = FloatArray(gas.wide * gas.high * 2)
    private val ink = FloatArray(gas.wide * gas.high * 3)
    private var fresh = false

    /** Both as the GPU keeps them, packed here so the drawing thread only hands them over: the drift in half floats, the ink's square root in ten bits a channel. */
    private val driftBytes = bytes(drift.size * 2).asShortBuffer()
    private val inkBytes = bytes(ink.size / 3 * 4).asIntBuffer()
    private val halves = ShortArray(drift.size)
    private val inks = IntArray(ink.size / 3)
    private var driftTexture = 0
    private var inkTexture = 0

    /** How long the last step took, in milliseconds. */
    @Volatile
    var took = 0f
        private set

    init {
        Thread(::run, "cockpit-gas").apply {
            isDaemon = true
            start()
        }
    }

    /** Tells the gas to do [act] before its next step. */
    fun tell(act: Gas.() -> Unit) = synchronized(lock) { if (told.size < MOST_TOLD) told += act }.let { }

    /** Lets [seconds] pass. */
    fun turn(seconds: Float) = synchronized(lock) {
        due += seconds
        if (due >= STEP) lock.notifyAll()
    }

    private fun run() {
        var acts = ArrayList<Gas.() -> Unit>()
        while (true) {
            val seconds = synchronized(lock) {
                while (due < STEP) lock.wait()
                val now = told
                told = acts
                acts = now
                due.also { due = 0f }
            }
            val began = System.nanoTime()
            for (act in acts) gas.act()
            acts.clear()
            gas.step(seconds)
            gas.copyTo(drift, ink)
            synchronized(drift) {
                for (i in halves.indices) halves[i] = half(drift[i])
                for (i in inks.indices) inks[i] = tenth(ink[i * 3]) or (tenth(ink[i * 3 + 1]) shl 10) or (tenth(ink[i * 3 + 2]) shl 20)
                fresh = true
            }
            took = (System.nanoTime() - began) / 1e6f
        }
    }

    /** Makes the textures, in a new drawing context. */
    fun open() {
        driftTexture = newTexture(GLES30.GL_LINEAR, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RG16F, gas.wide, gas.high)
        inkTexture = newTexture(GLES30.GL_LINEAR, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGB10_A2, gas.wide, gas.high)
        synchronized(drift) { fresh = true }
    }

    /** Hands the newest state to the GPU if there is one, and points [program] at it. */
    fun pour(program: Program) {
        val pours = synchronized(drift) {
            if (fresh) {
                driftBytes.clear()
                driftBytes.put(halves).position(0)
                inkBytes.clear()
                inkBytes.put(inks).position(0)
            }
            fresh.also { fresh = false }
        }
        program.texture("u_drift", 1, driftTexture)
        if (pours) GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, gas.wide, gas.high, GLES30.GL_RG, GLES30.GL_HALF_FLOAT, driftBytes)
        program.texture("u_ink", 2, inkTexture)
        if (pours) GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, gas.wide, gas.high, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_INT_2_10_10_10_REV, inkBytes)
    }

    private fun bytes(size: Int) = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())

    /** An ink of 0 to [Gas.MOST_INK] as its square root in ten bits, so the darks keep their steps. */
    private fun tenth(ink: Float): Int = (sqrt(ink / Gas.MOST_INK) * 1023f + .5f).toInt().coerceIn(0, 1023)

    /** A half float: the drift stays within a few thousand pixels, so only what is too small to see needs care. */
    private fun half(value: Float): Short {
        val bits = value.toRawBits()
        val exponent = (bits ushr 23 and 0xFF) - 112
        if (exponent <= 0) return 0
        val sign = bits ushr 16 and 0x8000
        return (if (exponent > 30) sign or 0x7BFF else sign or (exponent shl 10) or (bits ushr 13 and 0x3FF)).toShort()
    }

    private companion object {
        /** A thirtieth of a second, a shade under, so two frames are always enough. */
        const val STEP = .031f

        /** So a stalled gas never hoards pushes. */
        const val MOST_TOLD = 256
    }
}
