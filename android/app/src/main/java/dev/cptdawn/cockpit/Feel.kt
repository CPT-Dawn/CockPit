package dev.cptdawn.cockpit

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt

/**
 * What the tablet feels through its accelerometer: which way is down across its picture, and a knock
 * on the desk it stands on. It reports both to [felt]: the tilt in radians, 0 with the picture
 * upright, and the knock, 0 for none and 1 for a hard one. The sensor's axes are the tablet's own,
 * so [rotation] tells how the picture is turned on it (a [Surface] constant).
 */
class Feel(private val rotation: () -> Int, private val felt: (tilt: Float, knock: Float) -> Unit) : SensorEventListener {
    private val steady = FloatArray(3)
    private var last = 0L

    /** Reads one sample, [x] right, [y] up and [z] out of the picture, in metres a second squared, at [nanos]. */
    fun sample(x: Float, y: Float, z: Float, nanos: Long) {
        if (last == 0L) {
            steady[0] = x
            steady[1] = y
            steady[2] = z
        }
        val seconds = if (last == 0L) 0f else ((nanos - last) / 1e9f).coerceIn(0f, .1f)
        last = nanos
        val dx = x - steady[0]
        val dy = y - steady[1]
        val dz = z - steady[2]
        val share = 1f - exp(-seconds / SETTLES)
        steady[0] += dx * share
        steady[1] += dy * share
        steady[2] += dz * share
        val shaken = sqrt(dx * dx + dy * dy + dz * dz)
        val knock = ((shaken - STILL) / (HARD - STILL)).coerceIn(0f, 1f)
        // Lying flat, down is out of the picture's back, and no way across it.
        val across = max(abs(steady[0]), abs(steady[1]))
        felt(if (across < FLAT) 0f else atan2(steady[0], steady[1]), knock)
    }

    override fun onSensorChanged(event: SensorEvent) {
        val (x, y, z) = event.values
        when (rotation()) {
            Surface.ROTATION_90 -> sample(-y, x, z, event.timestamp)
            Surface.ROTATION_180 -> sample(-x, -y, z, event.timestamp)
            Surface.ROTATION_270 -> sample(y, -x, z, event.timestamp)
            else -> sample(x, y, z, event.timestamp)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    /** Starts to feel; does nothing on a tablet that cannot. */
    fun start(sensors: SensorManager) {
        last = 0L
        val sensor = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        sensors.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
    }

    fun stop(sensors: SensorManager) = sensors.unregisterListener(this)

    private companion object {
        /** How long the steady pull takes to follow a turn of the tablet, in seconds. */
        const val SETTLES = .35f

        /** The least shake that counts, over the sensor's own noise and a typing hand, and the hardest. */
        const val STILL = .45f
        const val HARD = 5f

        /** The least pull across the picture that tells which way is down. */
        const val FLAT = 1.6f
    }
}
