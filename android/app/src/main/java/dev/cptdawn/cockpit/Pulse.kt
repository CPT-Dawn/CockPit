package dev.cptdawn.cockpit

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.floatOrNull

/**
 * How the PC's music sounds this moment, as the Host hears it (ADR 0005): the loudness of its eight
 * [bands], from the lowest to the highest, and how hard a drum has just hit ([kick]), each 0 to 1;
 * and where each band lies between the two channels ([pan]), from -1, all left, to 1, all right.
 */
class Pulse(val bands: FloatArray, val kick: Float, val pan: FloatArray = FloatArray(BANDS)) {
    companion object {
        const val BANDS = 8

        private const val HEAD = "{\"pulse\":"

        /** The Pulse's number for the loudest there is, in `bands` and `kick`. */
        private const val LOUDEST = 255f

        /** The Pulse's number for a band all on the right, in `pan`. */
        private const val SIDE = 100f

        /** The Pulse on [line], or null for any other line of the Link, or a Pulse this app cannot read. */
        fun of(line: String): Pulse? {
            // Thirty come a second, so a Snapshot is told apart without reading it.
            if (!marks(line)) return null
            val pulse = runCatching { Json.parseToJsonElement(line) }.getOrNull().let { (it as? JsonObject)?.get("pulse") as? JsonObject } ?: return null
            val bands = eight(pulse["bands"]) ?: return null
            val kick = number(pulse["kick"]) ?: return null
            // A Host from before the Pulse had a pan sends none: all is in the middle then.
            val pan = if ("pan" in pulse) eight(pulse["pan"]) ?: return null else FloatArray(BANDS)
            for (i in 0 until BANDS) {
                bands[i] = (bands[i] / LOUDEST).coerceIn(0f, 1f)
                pan[i] = (pan[i] / SIDE).coerceIn(-1f, 1f)
            }
            return Pulse(bands, (kick / LOUDEST).coerceIn(0f, 1f), pan)
        }

        /** One number for each band, or null for anything else. */
        private fun eight(value: JsonElement?): FloatArray? {
            val numbers = (value as? JsonArray)?.map { number(it) ?: return null } ?: return null
            return numbers.takeIf { it.size == BANDS }?.toFloatArray()
        }

        private fun number(value: JsonElement?): Float? = (value as? JsonPrimitive)?.takeUnless { it.isString }?.floatOrNull

        /** Whether [line] is a Pulse at all, readable or not: it says nothing about the PC's state. */
        fun marks(line: String): Boolean = line.startsWith(HEAD)
    }
}
