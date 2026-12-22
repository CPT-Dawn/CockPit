package dev.cptdawn.cockpit

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.floatOrNull

/**
 * How the PC's music sounds this moment, as the Host hears it (ADR 0005): the loudness of its eight
 * [bands], from the lowest to the highest, and how hard a drum has just hit ([kick]), each 0 to 1.
 */
class Pulse(val bands: FloatArray, val kick: Float) {
    companion object {
        const val BANDS = 8

        private const val HEAD = "{\"pulse\":"

        /** The Pulse on [line], or null for any other line of the Link, or a Pulse this app cannot read. */
        fun of(line: String): Pulse? {
            // Thirty come a second, so a Snapshot is told apart without reading it.
            if (!marks(line)) return null
            val pulse = runCatching { Json.parseToJsonElement(line) }.getOrNull().let { (it as? JsonObject)?.get("pulse") as? JsonObject } ?: return null
            fun share(value: JsonElement?): Float? = (value as? JsonPrimitive)?.takeUnless { it.isString }?.floatOrNull?.let { (it / 255f).coerceIn(0f, 1f) }
            val bands = (pulse["bands"] as? JsonArray)?.map { share(it) ?: return null } ?: return null
            if (bands.size != BANDS) return null
            return Pulse(bands.toFloatArray(), share(pulse["kick"]) ?: return null)
        }

        /** Whether [line] is a Pulse at all, readable or not: it says nothing about the PC's state. */
        fun marks(line: String): Boolean = line.startsWith(HEAD)
    }
}
