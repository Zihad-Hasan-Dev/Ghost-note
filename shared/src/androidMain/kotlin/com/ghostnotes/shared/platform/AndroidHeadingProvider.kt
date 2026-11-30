package com.ghostnotes.shared.platform

import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import com.ghostnotes.shared.domain.spatial.CompassMath
import com.ghostnotes.shared.domain.spatial.DeviceHeading
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.HeadingSmoother
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

/**
 * The compass on Android. Prefers the fused rotation-vector sensor (gyroscope-stabilised); falls back
 * to the accelerometer + magnetometer. Magnetic north is corrected to true north with the World
 * Magnetic Model built into Android ([GeomagneticField]), which works offline.
 * The sensors are registered only while [headings] is collected.
 */
class AndroidHeadingProvider(context: Context) : HeadingProvider {
    private val sensors = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager

    private val rotation: Sensor? get() = sensors?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val accelerometer: Sensor? get() = sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val magnetometer: Sensor? get() = sensors?.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)

    override fun isAvailable(): Boolean = sensors != null && (rotation != null || (accelerometer != null && magnetometer != null))

    override fun headings(near: GeoCoordinate?): Flow<DeviceHeading> = callbackFlow {
        val manager = sensors
        if (manager == null || !isAvailable()) { close(); return@callbackFlow }
        val declination = near?.let {
            GeomagneticField(it.latitude.toFloat(), it.longitude.toFloat(), 0f, System.currentTimeMillis()).declination.toDouble()
        } ?: 0.0
        val smoother = HeadingSmoother(alpha = 0.25)
        val r = FloatArray(9)
        val gravity = FloatArray(3)
        val geomagnetic = FloatArray(3)
        var haveGravity = false
        var haveMagnet = false
        var statusAccuracy = SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM
        var lastSent = 0L

        fun emit(estimatedAccuracyDeg: Double?) {
            val heading = CompassMath.cameraHeadingDeg(r, declination) ?: return
            val smooth = smoother.add(heading)
            val now = System.currentTimeMillis()
            if (now - lastSent < MIN_INTERVAL_MS) return
            lastSent = now
            val accuracy = estimatedAccuracyDeg ?: when (statusAccuracy) {
                SensorManager.SENSOR_STATUS_ACCURACY_HIGH -> 10.0
                SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM -> 20.0
                SensorManager.SENSOR_STATUS_ACCURACY_LOW -> 35.0
                else -> 60.0
            }
            // A heading that keeps swinging is less certain than the sensor claims.
            val unsteady = (1.0 - smoother.steadiness) * 90.0
            trySend(DeviceHeading(smooth, (accuracy + unsteady).coerceIn(3.0, 90.0), now))
        }

        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                when (e.sensor.type) {
                    Sensor.TYPE_ROTATION_VECTOR -> {
                        SensorManager.getRotationMatrixFromVector(r, e.values)
                        // values[4] is the estimated heading accuracy in radians, or -1 when unknown.
                        val est = e.values.getOrNull(4)?.takeIf { it > 0f }?.let { Math.toDegrees(it.toDouble()) }
                        emit(est)
                    }
                    Sensor.TYPE_ACCELEROMETER -> { e.values.copyInto(gravity, 0, 0, 3); haveGravity = true }
                    Sensor.TYPE_MAGNETIC_FIELD -> {
                        e.values.copyInto(geomagnetic, 0, 0, 3); haveMagnet = true
                        if (haveGravity && SensorManager.getRotationMatrix(r, null, gravity, geomagnetic)) emit(null)
                    }
                }
            }

            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) { statusAccuracy = accuracy }
        }
        val rv = rotation
        if (rv != null) {
            manager.registerListener(listener, rv, SensorManager.SENSOR_DELAY_UI)
        } else {
            manager.registerListener(listener, accelerometer, SensorManager.SENSOR_DELAY_UI)
            manager.registerListener(listener, magnetometer, SensorManager.SENSOR_DELAY_UI)
        }
        awaitClose { manager.unregisterListener(listener) }
    }.conflate()

    private companion object {
        const val MIN_INTERVAL_MS = 100L
    }
}
