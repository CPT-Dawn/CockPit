package dev.cptdawn.cockpit.stage

import android.opengl.GLES30
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/** A linked shader pair, its uniforms looked up once. */
internal class Program(name: String, vertex: String, fragment: String) {
    private val id: Int = GLES30.glCreateProgram()
    private val uniforms = HashMap<String, Int>()

    init {
        GLES30.glAttachShader(id, compile(name, GLES30.GL_VERTEX_SHADER, vertex))
        GLES30.glAttachShader(id, compile(name, GLES30.GL_FRAGMENT_SHADER, fragment))
        GLES30.glLinkProgram(id)
        val linked = IntArray(1)
        GLES30.glGetProgramiv(id, GLES30.GL_LINK_STATUS, linked, 0)
        if (linked[0] == 0) Log.e(TAG, "$name does not link: ${GLES30.glGetProgramInfoLog(id)}")
    }

    private fun compile(name: String, kind: Int, source: String): Int {
        val shader = GLES30.glCreateShader(kind)
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == 0) Log.e(TAG, "$name does not compile: ${GLES30.glGetShaderInfoLog(shader)}")
        return shader
    }

    fun use() = GLES30.glUseProgram(id)

    private fun at(name: String): Int = uniforms.getOrPut(name) { GLES30.glGetUniformLocation(id, name) }

    fun set(name: String, x: Float) = GLES30.glUniform1f(at(name), x)

    fun set(name: String, x: Float, y: Float) = GLES30.glUniform2f(at(name), x, y)

    fun set(name: String, x: Float, y: Float, z: Float) = GLES30.glUniform3f(at(name), x, y, z)

    fun set(name: String, x: Float, y: Float, z: Float, w: Float) = GLES30.glUniform4f(at(name), x, y, z, w)

    fun set(name: String, vec4s: FloatArray) = GLES30.glUniform4fv(at(name), vec4s.size / 4, vec4s, 0)

    /** Points the sampler [name] at texture [unit], which holds [texture]. */
    fun texture(name: String, unit: Int, texture: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glUniform1i(at(name), unit)
    }

    private companion object {
        const val TAG = "CockPitStage"
    }
}

/** A texture to draw into, ten bits a channel so dark ramps do not band; with [alpha], eight bits and an alpha that holds a value. */
internal class Target(val width: Int, val height: Int, alpha: Boolean = false) {
    val texture: Int
    private val framebuffer: Int

    init {
        texture = newTexture(GLES30.GL_LINEAR, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, if (alpha) GLES30.GL_RGBA8 else GLES30.GL_RGB10_A2, width, height)
        val ids = IntArray(1)
        GLES30.glGenFramebuffers(1, ids, 0)
        framebuffer = ids[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffer)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, texture, 0)
    }

    /** Draws go here from now on, over what it holds. */
    fun resume() {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffer)
        GLES30.glViewport(0, 0, width, height)
    }

    /** Draws go here from now on, over black: the clear also spares the tablet's GPU from loading the old pixels. */
    fun begin() {
        resume()
        GLES30.glClearColor(0f, 0f, 0f, 0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
    }
}

/** A new texture, bound, with its filter and wrap set. */
internal fun newTexture(filter: Int, wrap: Int): Int {
    val ids = IntArray(1)
    GLES30.glGenTextures(1, ids, 0)
    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ids[0])
    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, filter)
    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, if (filter == GLES30.GL_NEAREST) filter else GLES30.GL_LINEAR)
    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, wrap)
    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, wrap)
    return ids[0]
}

/** One unit square, corners 0 to 1, that every full-screen pass and celestial body is drawn on. */
internal class Square {
    private val vao: Int

    init {
        val ids = IntArray(1)
        GLES30.glGenVertexArrays(1, ids, 0)
        vao = ids[0]
        GLES30.glBindVertexArray(vao)
        GLES30.glGenBuffers(1, ids, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, ids[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, 32, floats(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)), GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, 0)
        GLES30.glBindVertexArray(0)
    }

    fun draw() {
        GLES30.glBindVertexArray(vao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    /** Draws [high] strips of [wide] squares each, whose corners the program places by their numbers. */
    fun strips(wide: Int, high: Int) {
        GLES30.glBindVertexArray(vao)
        GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLE_STRIP, 0, 2 * (wide + 1), high)
    }
}

private fun floats(values: FloatArray): FloatBuffer =
    ByteBuffer.allocateDirect(values.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(values)
        position(0)
    }

/**
 * What a frame draws in one call: records of floats, one attribute for each of [sizes], filled
 * anew each frame. With [instanced] a record is a whole square; without, it is a vertex of [mode].
 */
internal class Batch(private val sizes: IntArray, private val instanced: Boolean, private val mode: Int = GLES30.GL_TRIANGLE_STRIP) {
    private val stride = sizes.sum()
    private var data = FloatArray(stride * 256)
    private var direct = floats(data)
    private var used = 0
    private val vao: Int
    private val vbo: Int

    /** How many records the batch holds. */
    val count: Int get() = used / stride

    init {
        val ids = IntArray(1)
        GLES30.glGenVertexArrays(1, ids, 0)
        vao = ids[0]
        GLES30.glBindVertexArray(vao)
        GLES30.glGenBuffers(1, ids, 0)
        vbo = ids[0]
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        var offset = 0
        for ((i, size) in sizes.withIndex()) {
            GLES30.glEnableVertexAttribArray(i)
            GLES30.glVertexAttribPointer(i, size, GLES30.GL_FLOAT, false, stride * 4, offset * 4)
            if (instanced) GLES30.glVertexAttribDivisor(i, 1)
            offset += size
        }
        GLES30.glBindVertexArray(0)
    }

    fun clear() {
        used = 0
    }

    /** Room for one more record: where it starts in the array this returns through [write]. */
    inline fun add(write: (FloatArray, Int) -> Unit) {
        if (used + stride > data.size) data = data.copyOf(data.size * 2)
        write(data, used)
        used += stride
    }

    /** Hands the frame's records to the GPU, once; both passes then draw them. */
    fun upload() {
        if (used == 0) return
        if (direct.capacity() < used) direct = floats(data)
        direct.clear()
        direct.put(data, 0, used)
        direct.position(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, used * 4, direct, GLES30.GL_STREAM_DRAW)
    }

    fun draw() {
        if (used == 0) return
        GLES30.glBindVertexArray(vao)
        if (instanced) GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLE_STRIP, 0, 4, count) else GLES30.glDrawArrays(mode, 0, count)
    }
}
