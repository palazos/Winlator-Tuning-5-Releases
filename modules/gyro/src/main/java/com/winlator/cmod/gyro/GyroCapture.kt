package com.winlator.cmod.gyro

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import kotlin.math.abs

/** Live tilt for the calibration dialog. Independent of the game session listener. */
internal class GyroCapture(context: Context) {
    private val sensorManager = context.applicationContext
        .getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val gravitySensor = sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY)
        ?: sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gyroSensor = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val main = Handler(Looper.getMainLooper())
    private val up = floatArrayOf(0f, 0f, 1f)
    private var rotationOf: () -> Int = { 0 }
    private var onSample: ((FloatArray, FloatArray) -> Unit)? = null
    private var neutral: FloatArray? = null
    private var yawDegrees = 0f
    private var gyroTimestamp = 0L
    private var registered = false

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (event.sensor.type == Sensor.TYPE_GYROSCOPE) {
                val dt = if (gyroTimestamp == 0L) 0.016f else {
                    ((event.timestamp - gyroTimestamp) / 1_000_000_000f).coerceIn(0f, 0.1f)
                }
                gyroTimestamp = event.timestamp
                val rate = GyroMath.yawAboutUp(
                    event.values[0], event.values[1], event.values[2],
                    up[0], up[1], up[2]
                )
                if (abs(rate) >= 1.5f) yawDegrees += rate * dt
                return
            }
            val x = event.values[0]
            val y = event.values[1]
            val z = event.values[2]
            val mag = Math.sqrt((x * x + y * y + z * z).toDouble()).toFloat()
            if (mag > 1e-3f) {
                up[0] = x / mag
                up[1] = y / mag
                up[2] = z / mag
            }
            val gravity = GyroMath.screenGravity(rotationOf(), x, y, z)
            val base = neutral
            val tilt = if (base == null) floatArrayOf(0f, 0f, 0f) else GyroMath.tiltFromGravity(base, gravity)
            tilt[0] = yawDegrees
            val callback = onSample ?: return
            main.post { callback(tilt, gravity) }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    fun start(rotation: () -> Int, onSample: (FloatArray, FloatArray) -> Unit) {
        rotationOf = rotation
        this.onSample = onSample
        if (registered) return
        registered = true
        gyroTimestamp = 0L
        yawDegrees = 0f
        gravitySensor?.let { sensorManager.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME) }
        gyroSensor?.let { sensorManager.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME) }
    }

    fun setNeutral(gravity: FloatArray) {
        neutral = gravity.copyOf()
        yawDegrees = 0f
    }

    fun stop() {
        onSample = null
        if (!registered) return
        sensorManager.unregisterListener(listener)
        registered = false
        gyroTimestamp = 0L
        yawDegrees = 0f
        neutral = null
    }
}
