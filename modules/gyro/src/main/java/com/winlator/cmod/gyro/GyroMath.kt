package com.winlator.cmod.gyro

import kotlin.math.abs

internal data class MouseStep(val dx: Int, val dy: Int, val remX: Float, val remY: Float)

/** Tilt and rate mapped to a stick or to pointer motion. No Android types. */
internal object GyroMath {
    const val PIXELS_PER_SECOND = 700f

    fun wrapRadians(delta: Float): Float {
        val turn = (Math.PI * 2.0).toFloat()
        var x = delta % turn
        val half = Math.PI.toFloat()
        if (x > half) x -= turn
        if (x < -half) x += turn
        return x
    }

    /** [sample] is yaw, pitch, roll in degrees (Hold) or degrees per second (Rate). */
    fun axisOutput(
        sample: FloatArray,
        source: String,
        invert: Boolean,
        scale: Float,
        deadzone: Float
    ): Float {
        val raw = when (source) {
            "yaw" -> sample[0]
            "pitch" -> sample[1]
            "roll" -> sample[2]
            else -> return 0f
        }
        if (scale <= 0.01f) return 0f
        var value = (raw / scale).coerceIn(-1f, 1f)
        if (invert) value = -value
        val zone = deadzone.coerceIn(0f, 0.9f)
        val magnitude = abs(value)
        if (magnitude <= zone) return 0f
        val shaped = ((magnitude - zone) / (1f - zone)).coerceIn(0f, 1f)
        return if (value < 0f) -shaped else shaped
    }

    fun mouseStep(x: Float, y: Float, dtSec: Float, remX: Float, remY: Float): MouseStep {
        val dt = when {
            dtSec.isNaN() || dtSec <= 0f -> 0.016f
            dtSec > 0.1f -> 0.1f
            else -> dtSec
        }
        val accX = remX + x * PIXELS_PER_SECOND * dt
        val accY = remY + y * PIXELS_PER_SECOND * dt
        val dx = accX.toInt()
        val dy = accY.toInt()
        return MouseStep(dx, dy, accX - dx, accY - dy)
    }
}
