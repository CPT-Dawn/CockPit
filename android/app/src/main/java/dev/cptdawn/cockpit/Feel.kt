package dev.cptdawn.cockpit

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * What the tablet feels through its accelerometer: a knock on the desk it stands on. It reports each
 * sample's knock to [felt], 0 for none and 1 for a hard one.
 */
class Feel(private val felt: (knock: Float) -> Unit) : SensorEventListener {
    /** The pull that is always there, which a knock stands out from. */
    private val steady = FloatArray(3)
    private var last = 0L

    /** Reads one sample along the tablet's three axes, in metres a second squared, at [nanos]. */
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
        felt(((shaken - STILL) / (HARD - STILL)).coerceIn(0f, 1f))
    }

    override fun onSensorChanged(event: SensorEvent) = sample(event.values[0], event.values[1], event.values[2], event.timestamp)

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    /** Starts to feel; does nothing on a tablet that cannot. */
    fun start(sensors: SensorManager) {
        last = 0L
        val sensor = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        sensors.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
    }

    fun stop(sensors: SensorManager) = sensors.unregisterListener(this)

    private companion object {
        /** How long the steady pull takes to follow the tablet to a new stand, in seconds. */
        const val SETTLES = .35f

        /** The least shake that counts, over the sensor's own noise and a typing hand, and the hardest, in metres a second squared. */
        const val STILL = .45f
        const val HARD = 5f
    }
}
