package com.winlator.cmod.gyro

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

internal data class MouseStep(val dx: Int, val dy: Int, val remX: Float, val remY: Float)

/** Tilt and rate mapped to a stick or to pointer motion. No Android types. */
internal object GyroMath {
    const val PIXELS_PER_SECOND = 700f

    /** Hold sticks only. 1.4 softens a small tilt and still reaches full lock. */
    const val HOLD_STICK_CURVE = 1.4f
    const val CURVE_MIN = 0.5f
    const val CURVE_MAX = 3.0f
    /** Averages Hold stick angles before the deadzone and the curve. */
    const val HOLD_STICK_SMOOTH_SEC = 0.05f
    /** A shorter pose is treated as unset and the sensitivity slider is used. */
    const val MIN_LOCK_DEGREES = 5f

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
        deadzone: Float,
        curve: Float = 1f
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
        val exponent = curve.coerceIn(CURVE_MIN, CURVE_MAX)
        val curved = if (abs(exponent - 1f) <= 0.001f) {
            shaped
        } else {
            shaped.toDouble().pow(exponent.toDouble()).toFloat()
        }
        return if (value < 0f) -curved else curved
    }

    /** 0 is the calm end (3.0). The last step is the lively end (0.5). */
    fun curveSteps(): Int = ((CURVE_MAX - CURVE_MIN) / 0.1f).roundToInt()

    fun curveAt(progress: Int): Float {
        val tenths = (30 - progress).coerceIn(5, 30)
        return tenths / 10f
    }

    fun curveProgress(curve: Float): Int {
        val tenths = (curve * 10f).roundToInt().coerceIn(5, 30)
        return 30 - tenths
    }

    fun curveText(curve: Float): String {
        val tenths = (curve * 10f).roundToInt().coerceIn(5, 30)
        return "${tenths / 10}.${tenths % 10}"
    }

    fun fullLock(positive: Float, negative: Float, raw: Float, fallback: Float): Float {
        val chosen = if (raw >= 0f) positive else negative
        return if (chosen >= MIN_LOCK_DEGREES) chosen else fallback
    }

    /** Stick sources in a stable order. [axes] are the assigned source names. */
    fun calibrationSources(axes: List<String>): List<String> {
        val present = axes.toSet()
        return listOf("roll", "pitch", "yaw").filter { it in present }
    }

    fun calibrationSteps(sources: List<String>): List<String> {
        val steps = ArrayList<String>()
        steps.add("center")
        for (source in sources) {
            steps.add("$source+")
            steps.add("$source-")
        }
        return steps
    }

    /** Mean of the samples on the requested side. Null when the pose is too small or on the other side. */
    fun meanMatchingSign(values: List<Float>, positive: Boolean): Float? {
        val picked = values.filter { if (positive) it >= 1f else it <= -1f }
        if (picked.size < 4) return null
        val magnitude = abs(picked.sum() / picked.size)
        if (magnitude < MIN_LOCK_DEGREES) return null
        return magnitude.coerceAtMost(90f)
    }

    fun averageGravity(samples: List<FloatArray>): FloatArray? {
        if (samples.size < 4) return null
        var x = 0f
        var y = 0f
        var z = 0f
        for (sample in samples) {
            if (sample.size < 3) return null
            x += sample[0]
            y += sample[1]
            z += sample[2]
        }
        val mag = Math.sqrt((x * x + y * y + z * z).toDouble()).toFloat()
        if (mag < 1e-3f) return null
        return floatArrayOf(x / mag, y / mag, z / mag)
    }

    /** Shortest-path blend. [tauSec] is the smoothing time. */
    fun smoothAngle(previous: Float, sample: Float, dtSec: Float, tauSec: Float = HOLD_STICK_SMOOTH_SEC): Float {
        val dt = when {
            dtSec.isNaN() || dtSec <= 0f -> 0.02f
            dtSec > 0.1f -> 0.1f
            else -> dtSec
        }
        val alpha = dt / (dt + tauSec)
        return wrapDegrees(previous + alpha * wrapDegrees(sample - previous))
    }

    /**
     * Rotation matrix whose orientation angles match [azimuth], [pitch] and [roll] in degrees.
     * Same extraction as Android's getOrientation: Rz(-azimuth) then Rx(-pitch) then Ry(roll).
     */
    fun matrixFromOrientation(azimuth: Float, pitch: Float, roll: Float): FloatArray {
        val az = Math.toRadians((-azimuth).toDouble()).toFloat()
        val p = Math.toRadians((-pitch).toDouble()).toFloat()
        val r = Math.toRadians(roll.toDouble()).toFloat()
        return multiply(multiply(rotationZ(az), rotationX(p)), rotationY(r))
    }

    /** Yaw, pitch, roll of [current] relative to [neutral], in degrees. Pitch is not folded at the upright pose. */
    fun relativeDegrees(neutral: FloatArray, current: FloatArray): FloatArray {
        return orientationDegrees(multiply(transpose(neutral), current))
    }

    fun orientationDegrees(matrix: FloatArray): FloatArray {
        val yaw = Math.atan2(matrix[1].toDouble(), matrix[4].toDouble())
        val pitch = Math.asin((-matrix[7]).coerceIn(-1f, 1f).toDouble())
        val roll = Math.atan2((-matrix[6]).toDouble(), matrix[8].toDouble())
        return floatArrayOf(
            Math.toDegrees(yaw).toFloat(),
            Math.toDegrees(pitch).toFloat(),
            Math.toDegrees(roll).toFloat()
        )
    }

    fun rotated(neutral: FloatArray, azimuth: Float, pitch: Float, roll: Float): FloatArray {
        return multiply(neutral, matrixFromOrientation(azimuth, pitch, roll))
    }

    /**
     * Gyro rad/s in device axes to yaw, pitch, roll deg/s in screen axes.
     * [rotation] matches Surface.ROTATION_0..270 (0, 1, 2, 3). Signs follow
     * getOrientation, so a pitch in Hold and in Rate moves the same way.
     */
    /**
     * Hold sample. Pitch and roll follow gravity, so a heading drift does not
     * move them. Yaw is the heading change and can still wander.
     */
    /**
     * Landscape, long side left to right. [neutral] and [current] are unit
     * up-vectors in screen axes. Pitch lowers the top edge. Roll lowers the
     * right side, so a steering tilt moves the stick that way. The flat twist
     * is yaw and is not in these vectors.
     */
    fun tiltFromGravity(neutral: FloatArray, current: FloatArray): FloatArray {
        val crossX = neutral[1] * current[2] - neutral[2] * current[1]
        val crossY = neutral[2] * current[0] - neutral[0] * current[2]
        val crossZ = neutral[0] * current[1] - neutral[1] * current[0]
        val sinAngle = Math.sqrt((crossX * crossX + crossY * crossY + crossZ * crossZ).toDouble()).toFloat()
        val cosAngle = (neutral[0] * current[0] + neutral[1] * current[1] + neutral[2] * current[2]).coerceIn(-1f, 1f)
        if (sinAngle < 1e-4f) return floatArrayOf(0f, 0f, 0f)
        val angle = Math.atan2(sinAngle.toDouble(), cosAngle.toDouble())
        val toDeg = (180.0 / Math.PI)
        val pitch = (toDeg * angle * (-crossX / sinAngle)).toFloat()
        val roll = (toDeg * angle * (crossY / sinAngle)).toFloat()
        return floatArrayOf(0f, pitch, roll)
    }

    /**
     * Heading change, degrees per second. [gyro] and [up] are in device axes.
     * [up] points at the sky. Pushing the right side away from you is positive,
     * so the pointer X moves right.
     */
    fun yawAboutUp(gyroX: Float, gyroY: Float, gyroZ: Float, upX: Float, upY: Float, upZ: Float): Float {
        val alongUp = gyroX * upX + gyroY * upY + gyroZ * upZ
        return alongUp * (180.0 / Math.PI).toFloat()
    }

    fun screenGravity(rotation: Int, x: Float, y: Float, z: Float): FloatArray {
        val sx: Float
        val sy: Float
        val sz: Float
        when (rotation) {
            1 -> { sx = y; sy = -x; sz = z }
            2 -> { sx = -x; sy = -y; sz = z }
            3 -> { sx = -y; sy = x; sz = z }
            else -> { sx = x; sy = y; sz = z }
        }
        val mag = Math.sqrt((sx * sx + sy * sy + sz * sz).toDouble()).toFloat()
        if (mag < 1e-3f) return floatArrayOf(0f, 0f, 1f)
        return floatArrayOf(sx / mag, sy / mag, sz / mag)
    }

    fun stableHoldDegrees(neutral: FloatArray, current: FloatArray): FloatArray {
        val yaw = wrapDegrees(unfoldedYaw(current) - unfoldedYaw(neutral))
        val tilt = gravityTilt(neutral, current)
        return floatArrayOf(yaw, tilt[0], tilt[1])
    }

    /** 1 is the least sensitive stored scale, 100 the most. */
    fun sensitivity(rate: Boolean, degrees: Float): Int {
        val least = if (rate) 360f else 90f
        val most = if (rate) 20f else 5f
        val span = ((least - degrees) / (least - most)).coerceIn(0f, 1f)
        return Math.round(1f + span * 99f)
    }

    fun screenDegreesPerSecond(rotation: Int, x: Float, y: Float, z: Float): FloatArray {
        val sx: Float
        val sy: Float
        val sz: Float
        when (rotation) {
            1 -> { sx = y; sy = -x; sz = z }
            2 -> { sx = -x; sy = -y; sz = z }
            3 -> { sx = -y; sy = x; sz = z }
            else -> { sx = x; sy = y; sz = z }
        }
        val toDeg = (180.0 / Math.PI).toFloat()
        return floatArrayOf(-sz * toDeg, -sx * toDeg, sy * toDeg)
    }

    fun mouseStep(
        x: Float,
        y: Float,
        dtSec: Float,
        remX: Float,
        remY: Float,
        speedX: Float = PIXELS_PER_SECOND,
        speedY: Float = PIXELS_PER_SECOND
    ): MouseStep {
        val dt = when {
            dtSec.isNaN() || dtSec <= 0f -> 0.016f
            dtSec > 0.1f -> 0.1f
            else -> dtSec
        }
        val accX = remX + x * speedX * dt
        val accY = remY + y * speedY * dt
        val dx = accX.toInt()
        val dy = accY.toInt()
        return MouseStep(dx, dy, accX - dx, accY - dy)
    }

    private fun unfoldedYaw(matrix: FloatArray): Float {
        val yaw = Math.toDegrees(Math.atan2(matrix[1].toDouble(), matrix[4].toDouble())).toFloat()
        val roll = Math.toDegrees(Math.atan2((-matrix[6]).toDouble(), matrix[8].toDouble())).toFloat()
        return if (abs(yaw) > 90f && abs(roll) > 90f) wrapDegrees(yaw + 180f) else yaw
    }

    fun wrapDegrees(delta: Float): Float {
        var value = delta % 360f
        if (value > 180f) value -= 360f
        if (value < -180f) value += 360f
        return value
    }

    private fun gravityTilt(neutral: FloatArray, current: FloatArray): FloatArray {
        val nx = neutral[6]
        val ny = neutral[7]
        val nz = neutral[8]
        val cx = current[6]
        val cy = current[7]
        val cz = current[8]
        val crossX = ny * cz - nz * cy
        val crossY = nz * cx - nx * cz
        val crossZ = nx * cy - ny * cx
        val sinAngle = Math.sqrt((crossX * crossX + crossY * crossY + crossZ * crossZ).toDouble()).toFloat()
        val cosAngle = (nx * cx + ny * cy + nz * cz).coerceIn(-1f, 1f)
        if (sinAngle < 1e-4f) return floatArrayOf(0f, 0f)
        val angle = Math.atan2(sinAngle.toDouble(), cosAngle.toDouble()).toFloat()
        val pitch = Math.toDegrees((angle * crossX / sinAngle).toDouble()).toFloat()
        val roll = Math.toDegrees((angle * crossY / sinAngle).toDouble()).toFloat()
        return floatArrayOf(pitch, roll)
    }

    private fun rotationX(angle: Float): FloatArray {
        val c = Math.cos(angle.toDouble()).toFloat()
        val s = Math.sin(angle.toDouble()).toFloat()
        return floatArrayOf(1f, 0f, 0f, 0f, c, -s, 0f, s, c)
    }

    private fun rotationY(angle: Float): FloatArray {
        val c = Math.cos(angle.toDouble()).toFloat()
        val s = Math.sin(angle.toDouble()).toFloat()
        return floatArrayOf(c, 0f, s, 0f, 1f, 0f, -s, 0f, c)
    }

    private fun rotationZ(angle: Float): FloatArray {
        val c = Math.cos(angle.toDouble()).toFloat()
        val s = Math.sin(angle.toDouble()).toFloat()
        return floatArrayOf(c, -s, 0f, s, c, 0f, 0f, 0f, 1f)
    }

    private fun transpose(matrix: FloatArray): FloatArray {
        return floatArrayOf(
            matrix[0], matrix[3], matrix[6],
            matrix[1], matrix[4], matrix[7],
            matrix[2], matrix[5], matrix[8]
        )
    }

    private fun multiply(left: FloatArray, right: FloatArray): FloatArray {
        val out = FloatArray(9)
        for (row in 0..2) {
            for (col in 0..2) {
                var sum = 0f
                for (k in 0..2) sum += left[row * 3 + k] * right[k * 3 + col]
                out[row * 3 + col] = sum
            }
        }
        return out
    }
}
