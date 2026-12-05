package com.winlator.cmod.gyro

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.view.Surface
import kotlin.math.abs

internal interface GyroListener {
    /** Yaw, pitch, roll in degrees. Landscape: yaw twists flat, pitch lowers the top, roll lowers the right side. */
    fun onHold(degrees: FloatArray, dtSec: Float)
    /** How fast that tilt is changing, in degrees per second. */
    fun onRate(degreesPerSec: FloatArray, dtSec: Float)
}

/**
 * Landscape axes. Gravity gives pitch and roll. Yaw is the turn around the
 * vertical: the right side moving away from you, which gravity cannot see.
 */
internal class GyroSensors(context: Context) {
    private val sensorManager = context.applicationContext
        .getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val gravitySensor = sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY)
        ?: sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gyroSensor = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val main = Handler(Looper.getMainLooper())

    private val lock = Any()
    private var listener: GyroListener? = null
    private var rotationOf: () -> Int = { Surface.ROTATION_0 }
    private var token = 0
    private var registered = false
    private var savedGravity: FloatArray? = null
    private var savedRotation = Int.MIN_VALUE
    private var liveGravity: FloatArray? = null
    private var liveRotation = Int.MIN_VALUE
    private var gravityTimestamp = 0L
    private var gyroTimestamp = 0L
    private var lastTilt: FloatArray? = null
    private var yawDegrees = 0f
    private var yawRate = 0f
    private var pitchRate = 0f
    private var rollRate = 0f
    private val up = floatArrayOf(0f, 0f, 1f)

    private val sessionListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val current = listener ?: return
            val eventToken = token
            if (event.sensor.type == Sensor.TYPE_GYROSCOPE) {
                val dt = dtSeconds(gyroTimestamp, event.timestamp)
                gyroTimestamp = event.timestamp
                noteYaw(event.values[0], event.values[1], event.values[2], dt)
                return
            }
            rememberUp(event.values)
            val dt = dtSeconds(gravityTimestamp, event.timestamp)
            gravityTimestamp = event.timestamp
            val gravity = GyroMath.screenGravity(
                rotationOf(),
                event.values[0],
                event.values[1],
                event.values[2]
            )
            val tilt = tiltFrom(gravity)
            tilt[0] = yawDegrees
            if (eventToken != token) return
            current.onHold(tilt, dt)
            val previous = lastTilt
            lastTilt = tilt.copyOf()
            if (previous != null && dt >= 0.001f) {
                pitchRate = (tilt[1] - previous[1]) / dt
                rollRate = (tilt[2] - previous[2]) / dt
                current.onRate(floatArrayOf(yawRate, pitchRate, rollRate), dt)
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    fun setNeutral(neutral: GyroNeutral?) {
        synchronized(lock) {
            liveGravity = null
            liveRotation = Int.MIN_VALUE
            lastTilt = null
            yawDegrees = 0f
            yawRate = 0f
            savedGravity = neutral?.let { gravityOf(it) }
            savedRotation = neutral?.rotation ?: Int.MIN_VALUE
        }
    }

    fun ensureStarted(listener: GyroListener, rotation: () -> Int) {
        this.listener = listener
        rotationOf = rotation
        if (registered) return
        registered = true
        gravityTimestamp = 0L
        gyroTimestamp = 0L
        lastTilt = null
        yawDegrees = 0f
        yawRate = 0f
        gravitySensor?.let {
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
        gravityTimestamp = 0L
        gyroTimestamp = 0L
        lastTilt = null
        yawDegrees = 0f
        yawRate = 0f
    }

    /** One gravity sample in screen axes. [onResult] runs on the main thread. */
    fun readNeutral(rotation: Int, onResult: (FloatArray, Int) -> Unit) {
        val sensor = gravitySensor ?: return
        val oneShot = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                sensorManager.unregisterListener(this)
                val gravity = GyroMath.screenGravity(rotation, event.values[0], event.values[1], event.values[2])
                main.post { onResult(gravity, rotation) }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        sensorManager.registerListener(oneShot, sensor, SensorManager.SENSOR_DELAY_GAME)
    }

    private fun rememberUp(values: FloatArray) {
        val x = values[0]
        val y = values[1]
        val z = values[2]
        val mag = Math.sqrt((x * x + y * y + z * z).toDouble()).toFloat()
        if (mag < 1e-3f) return
        up[0] = x / mag
        up[1] = y / mag
        up[2] = z / mag
    }

    private fun noteYaw(gyroX: Float, gyroY: Float, gyroZ: Float, dt: Float) {
        val rate = GyroMath.yawAboutUp(gyroX, gyroY, gyroZ, up[0], up[1], up[2])
        yawRate = if (abs(rate) < 1.5f) 0f else rate
        yawDegrees += yawRate * dt
    }

    private fun tiltFrom(gravity: FloatArray): FloatArray {
        synchronized(lock) {
            val rotation = rotationOf()
            val saved = savedGravity
            val zero = if (saved != null && savedRotation == rotation) {
                saved
            } else {
                var live = liveGravity
                if (live == null || liveRotation != rotation) {
                    live = gravity.copyOf()
                    liveGravity = live
                    liveRotation = rotation
                }
                live
            }
            return GyroMath.tiltFromGravity(zero, gravity)
        }
    }

    private fun gravityOf(neutral: GyroNeutral): FloatArray? {
        val direct = neutral.gravity
        if (direct != null && direct.size == 3) return normalize(direct)
        val matrix = neutral.matrix
        if (matrix != null && matrix.size == 9) return normalize(floatArrayOf(matrix[6], matrix[7], matrix[8]))
        return null
    }

    private fun normalize(vector: FloatArray): FloatArray? {
        val mag = Math.sqrt((vector[0] * vector[0] + vector[1] * vector[1] + vector[2] * vector[2]).toDouble()).toFloat()
        if (abs(mag) < 1e-3f) return null
        return floatArrayOf(vector[0] / mag, vector[1] / mag, vector[2] / mag)
    }

    private fun dtSeconds(previous: Long, timestamp: Long): Float {
        if (previous == 0L) return 0.016f
        return ((timestamp - previous) / 1_000_000_000f).coerceIn(0f, 0.1f)
    }
}
