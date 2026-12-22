package dev.cptdawn.cockpit.stage

import android.opengl.GLES30

/**
 * Draws the gas's motes in one call: each a soft speck, or a short line when it is fast. They only
 * add light, so they need no order among themselves. Made anew in each drawing context.
 */
internal class Motes(private val gas: GasEngine) {
    private val program = Program("motes", MOTE_VERTEX, MOTE)
    private val vao: Int
    private val vbo: Int

    /** The state the GPU holds the motes of. */
    private var held = -1L

    init {
        val ids = IntArray(1)
        GLES30.glGenVertexArrays(1, ids, 0)
        vao = ids[0]
        GLES30.glBindVertexArray(vao)
        GLES30.glGenBuffers(1, ids, 0)
        vbo = ids[0]
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        // Its place and its streak, its size, then its colour in four bytes, as the solver packs them.
        GLES30.glVertexAttribPointer(0, 4, GLES30.GL_FLOAT, false, Gas.MOTE_BYTES, 0)
        GLES30.glVertexAttribPointer(1, 1, GLES30.GL_FLOAT, false, Gas.MOTE_BYTES, 16)
        GLES30.glVertexAttribPointer(2, 4, GLES30.GL_UNSIGNED_BYTE, true, Gas.MOTE_BYTES, 20)
        for (i in 0..2) {
            GLES30.glEnableVertexAttribArray(i)
            GLES30.glVertexAttribDivisor(i, 1)
        }
        GLES30.glBindVertexArray(0)
    }

    /** Adds the motes' light to what is drawn, dimmed by [power]: in the bloom for a [pass] of 1, on the screen for 0. Blending must be on. */
    fun draw(pass: Float, power: Float = 1f) {
        if (gas.moteCount == 0 || power <= 0f) return
        if (held != gas.state) {
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, gas.moteCount * Gas.MOTE_BYTES, gas.motes, GLES30.GL_STREAM_DRAW)
            held = gas.state
        }
        program.use()
        program.set("u_flip", if (pass > 0f) -1f else 1f)
        program.set("u_pass", pass)
        program.set("u_since", gas.since)
        program.set("u_power", power)
        GLES30.glBindVertexArray(vao)
        GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLE_STRIP, 0, 4, gas.moteCount)
    }
}

// The motes' shaders. As in Shaders.kt, positions are in design pixels, 1280 x 800, y downward.

/** A square stretched along each mote's streak, its head where the mote has come to since the gas's last step. */
private const val MOTE_VERTEX = """#version 300 es
precision highp float;
layout(location = 0) in vec4 a_mote;
layout(location = 1) in float a_size;
layout(location = 2) in vec4 a_light;
uniform float u_flip, u_pass, u_since, u_power;
out vec2 v_p;
flat out float v_long;
flat out vec3 v_light;
void main() {
  // The streak is the way of a thirtieth of a second.
  vec2 streak = a_mote.zw, head = a_mote.xy + streak * 30. * u_since;
  float way = length(streak);
  vec2 along = way > .01 ? streak / way : vec2(1., 0.), aside = vec2(-along.y, along.x);
  // The bloom has one pixel for four, so a mote is made wide enough there not to slip between them, and as much dimmer.
  float size = u_pass > .5 ? max(a_size, 4.) : max(a_size, 1.);
  vec2 c = vec2(gl_VertexID & 1, gl_VertexID >> 1) * 2. - 1.;
  // In sizes from the middle of the streak, whose half length is v_long.
  v_long = way * .5 / size;
  v_p = vec2(c.x * (v_long + 1.), c.y);
  vec2 at = head - streak * .5 + (along * v_p.x + aside * v_p.y) * size;
  // The longer the streak, the thinner its light is spread.
  v_light = a_light.rgb * u_power * (a_size / size) * inversesqrt(1. + v_long);
  gl_Position = vec4(at.x / 640. - 1., (1. - at.y / 400.) * u_flip, 0., 1.);
}
"""

/** Soft across, and fading from the head to the tail. Its alpha is nothing, so what is drawn only gains light. */
private const val MOTE = """#version 300 es
precision mediump float;
in vec2 v_p;
flat in float v_long;
flat in vec3 v_light;
out vec4 o;
void main() {
  vec2 q = vec2(max(abs(v_p.x) - v_long, 0.), v_p.y);
  float a = max(1. - dot(q, q), 0.);
  float tail = .5 + .5 * v_p.x / (v_long + 1.);
  o = vec4(v_light * a * a * mix(1., tail, min(v_long, 1.)), 0.);
}
"""
