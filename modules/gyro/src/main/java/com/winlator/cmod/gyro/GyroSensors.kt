package com.winlator.cmod.gyro

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.view.Surface

internal interface GyroListener {
    /** Yaw, pitch, roll relative to the neutral, in degrees. */
    fun onHold(degrees: FloatArray, dtSec: Float)
    /** Yaw, pitch, roll in degrees per second, in screen axes. */
    fun onRate(degreesPerSec: FloatArray, dtSec: Float)
}

/**
 * Hold reads the fused rotation vector. Rate reads the gyroscope and uses the
 * same fusion only to express that spin in the screen's axes.
 */
internal class GyroSensors(context: Context) {
    private val sensorManager = context.applicationContext
        .getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rotationSensor = sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
        ?: sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val gyroSensor = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val main = Handler(Looper.getMainLooper())

    private val lock = Any()
    private var listener: GyroListener? = null
    private var rotationOf: () -> Int = { Surface.ROTATION_0 }
    private var token = 0
    private var registered = false
    private var savedNeutral: FloatArray? = null
    private var savedRotation = Int.MIN_VALUE
    private var liveNeutral: FloatArray? = null
    private var liveRotation = Int.MIN_VALUE
    private var screenMatrix: FloatArray? = null
    private var lastTimestamp = 0L

    private val orientation = FloatArray(3)
    private val matrix = FloatArray(9)
    private val remapped = FloatArray(9)

    private val sessionListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val current = listener ?: return
            val eventToken = token
            val dt = dtSeconds(event.timestamp)
            if (event.sensor.type == Sensor.TYPE_GYROSCOPE) {
                val rate = screenRate(event.values) ?: return
                if (eventToken != token) return
                current.onRate(rate, dt)
                return
            }
            val absolute = orientationOf(event.values) ?: return
            val relative = relativeToNeutral(absolute)
            if (eventToken != token) return
            current.onHold(relative, dt)
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    fun setNeutral(neutral: GyroNeutral?) {
        synchronized(lock) {
            liveNeutral = null
            liveRotation = Int.MIN_VALUE
            if (neutral == null) {
                savedNeutral = null
                savedRotation = Int.MIN_VALUE
            } else {
                savedNeutral = floatArrayOf(neutral.azimuth, neutral.pitch, neutral.roll)
                savedRotation = neutral.rotation
            }
        }
    }

    fun ensureStarted(listener: GyroListener, rotation: () -> Int) {
        this.listener = listener
        rotationOf = rotation
        if (registered) return
        registered = true
        lastTimestamp = 0L
        rotationSensor?.let {
            sensorManager.registerListener(sessionListener, it, SensorManager.SENSOR_DELAY_GAME)
        }
        gyroSensor?.let {
            sensorManager.registerListener(sessionListener, it, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    fun stop() {
        token++
        listener = null
        if (!registered) return
        sensorManager.unregisterListener(sessionListener)
        registered = false
        screenMatrix = null
        lastTimestamp = 0L
    }

    /** One orientation sample. [onResult] runs on the main thread. */
    fun readNeutral(rotation: Int, onResult: (FloatArray, Int) -> Unit) {
        val sensor = rotationSensor ?: return
        val oneShot = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                sensorManager.unregisterListener(this)
                val angles = orientationOf(event.values, rotation) ?: return
                val copy = angles.copyOf()
                main.post { onResult(copy, rotation) }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        sensorManager.registerListener(oneShot, sensor, SensorManager.SENSOR_DELAY_GAME)
    }

    private fun relativeToNeutral(absolute: FloatArray): FloatArray {
        synchronized(lock) {
            val rotation = rotationOf()
            val saved = savedNeutral
            val zero = if (saved != null && savedRotation == rotation) {
                saved
            } else {
                var live = liveNeutral
                if (live == null || liveRotation != rotation) {
                    live = absolute.copyOf()
                    liveNeutral = live
                    liveRotation = rotation
                }
                live
            }
            return floatArrayOf(
                Math.toDegrees(GyroMath.wrapRadians(absolute[0] - zero[0]).toDouble()).toFloat(),
                Math.toDegrees(GyroMath.wrapRadians(absolute[1] - zero[1]).toDouble()).toFloat(),
                Math.toDegrees(GyroMath.wrapRadians(absolute[2] - zero[2]).toDouble()).toFloat()
            )
        }
    }

    private fun screenRate(deviceRadPerSec: FloatArray): FloatArray? {
        val basis = screenMatrix ?: return null
        val x = deviceRadPerSec[0]
        val y = deviceRadPerSec[1]
        val z = deviceRadPerSec[2]
        val pitch = basis[0] * x + basis[1] * y + basis[2] * z
        val roll = basis[3] * x + basis[4] * y + basis[5] * z
        val yaw = basis[6] * x + basis[7] * y + basis[8] * z
        return floatArrayOf(
            Math.toDegrees(yaw.toDouble()).toFloat(),
            Math.toDegrees(pitch.toDouble()).toFloat(),
            Math.toDegrees(roll.toDouble()).toFloat()
        )
    }

    private fun orientationOf(vector: FloatArray, rotation: Int = rotationOf()): FloatArray? {
        synchronized(lock) {
            SensorManager.getRotationMatrixFromVector(matrix, vector)
            val axes = screenAxes(rotation)
            val remappedOk = SensorManager.remapCoordinateSystem(matrix, axes[0], axes[1], remapped)
            val used = if (remappedOk) remapped else matrix
            SensorManager.getOrientation(used, orientation)
            screenMatrix = used.copyOf()
            return floatArrayOf(orientation[0], orientation[1], orientation[2])
        }
    }

    private fun dtSeconds(timestamp: Long): Float {
        val previous = lastTimestamp
        lastTimestamp = timestamp
        if (previous == 0L) return 0.016f
        return ((timestamp - previous) / 1_000_000_000f).coerceIn(0f, 0.1f)
    }

    private fun screenAxes(rotation: Int): IntArray {
        return when (rotation) {
            Surface.ROTATION_90 -> intArrayOf(SensorManager.AXIS_Y, SensorManager.AXIS_MINUS_X)
            Surface.ROTATION_180 -> intArrayOf(SensorManager.AXIS_MINUS_X, SensorManager.AXIS_MINUS_Y)
            Surface.ROTATION_270 -> intArrayOf(SensorManager.AXIS_MINUS_Y, SensorManager.AXIS_X)
            else -> intArrayOf(SensorManager.AXIS_X, SensorManager.AXIS_Y)
        }
    }
}
