package com.winlator.cmod.gyro

import android.content.Context
import org.json.JSONObject
import java.io.File
import kotlin.math.roundToInt

internal data class GyroAxis(val source: String, val invert: Boolean)

internal data class GyroNeutral(
    val azimuth: Float,
    val pitch: Float,
    val roll: Float,
    val rotation: Int,
    val matrix: FloatArray? = null,
    val gravity: FloatArray? = null
)

internal data class GyroConfig(
    val enabled: Boolean,
    val mode: String,
    val neutral: GyroNeutral?,
    val deadzone: Float,
    val holdDegreesX: Float,
    val holdDegreesY: Float,
    val rateDegreesX: Float,
    val rateDegreesY: Float,
    val stickCurve: Float,
    val rollPositive: Float = 0f,
    val rollNegative: Float = 0f,
    val pitchPositive: Float = 0f,
    val pitchNegative: Float = 0f,
    val yawPositive: Float = 0f,
    val yawNegative: Float = 0f,
    val leftX: GyroAxis,
    val leftY: GyroAxis,
    val rightX: GyroAxis,
    val rightY: GyroAxis,
    val mouseX: GyroAxis,
    val mouseY: GyroAxis
) {
    val rate: Boolean get() = mode == "rate"

    fun drivesStick(): Boolean = listOf(leftX, leftY, rightX, rightY).any { it.source != "none" }

    fun drivesMouse(): Boolean = mouseX.source != "none" || mouseY.source != "none"

    fun stickSources(): List<String> {
        return GyroMath.calibrationSources(listOf(leftX.source, leftY.source, rightX.source, rightY.source))
    }

    fun stickFullLock(source: String, raw: Float, fallback: Float): Float {
        val positive: Float
        val negative: Float
        when (source) {
            "roll" -> { positive = rollPositive; negative = rollNegative }
            "pitch" -> { positive = pitchPositive; negative = pitchNegative }
            "yaw" -> { positive = yawPositive; negative = yawNegative }
            else -> return fallback
        }
        return GyroMath.fullLock(positive, negative, raw, fallback)
    }

    fun withRange(source: String, positive: Boolean, degrees: Float): GyroConfig {
        return when (source) {
            "roll" -> if (positive) copy(rollPositive = degrees) else copy(rollNegative = degrees)
            "pitch" -> if (positive) copy(pitchPositive = degrees) else copy(pitchNegative = degrees)
            "yaw" -> if (positive) copy(yawPositive = degrees) else copy(yawNegative = degrees)
            else -> this
        }
    }

    fun axis(id: String): GyroAxis = when (id) {
        "leftX" -> leftX
        "leftY" -> leftY
        "rightX" -> rightX
        "rightY" -> rightY
        "mouseX" -> mouseX
        "mouseY" -> mouseY
        else -> GyroAxis("none", false)
    }

    fun withAxis(id: String, axis: GyroAxis): GyroConfig = when (id) {
        "leftX" -> copy(leftX = axis)
        "leftY" -> copy(leftY = axis)
        "rightX" -> copy(rightX = axis)
        "rightY" -> copy(rightY = axis)
        "mouseX" -> copy(mouseX = axis)
        "mouseY" -> copy(mouseY = axis)
        else -> this
    }

    fun toJson(): JSONObject {
        val json = JSONObject()
        json.put("enabled", enabled)
        json.put("mode", mode)
        json.put("deadzone", deadzone.toDouble())
        json.put("holdDegreesX", holdDegreesX.toDouble())
        json.put("holdDegreesY", holdDegreesY.toDouble())
        json.put("rateDegreesX", rateDegreesX.toDouble())
        json.put("rateDegreesY", rateDegreesY.toDouble())
        json.put("stickCurve", stickCurve.toDouble())
        json.put("rollPositive", rollPositive.toDouble())
        json.put("rollNegative", rollNegative.toDouble())
        json.put("pitchPositive", pitchPositive.toDouble())
        json.put("pitchNegative", pitchNegative.toDouble())
        json.put("yawPositive", yawPositive.toDouble())
        json.put("yawNegative", yawNegative.toDouble())
        val zero = neutral
        if (zero != null) {
            json.put("neutralAzimuth", zero.azimuth.toDouble())
            json.put("neutralPitch", zero.pitch.toDouble())
            json.put("neutralRoll", zero.roll.toDouble())
            json.put("neutralRotation", zero.rotation)
            val stored = zero.matrix
            if (stored != null && stored.size == 9) {
                val rows = org.json.JSONArray()
                for (value in stored) rows.put(value.toDouble())
                json.put("neutralMatrix", rows)
            }
            val gravity = zero.gravity
            if (gravity != null && gravity.size == 3) {
                val rows = org.json.JSONArray()
                for (value in gravity) rows.put(value.toDouble())
                json.put("neutralGravity", rows)
            }
        }
        json.put("leftX", leftX.toJson())
        json.put("leftY", leftY.toJson())
        json.put("rightX", rightX.toJson())
        json.put("rightY", rightY.toJson())
        json.put("mouseX", mouseX.toJson())
        json.put("mouseY", mouseY.toJson())
        return json
    }

    companion object {
        private val NONE = GyroAxis("none", false)

        val DEFAULT = GyroConfig(
            enabled = false,
            mode = "hold",
            neutral = null,
            deadzone = 0.12f,
            holdDegreesX = 25f,
            holdDegreesY = 25f,
            rateDegreesX = 120f,
            rateDegreesY = 120f,
            stickCurve = GyroMath.HOLD_STICK_CURVE,
            leftX = NONE,
            leftY = GyroAxis("pitch", false),
            rightX = GyroAxis("roll", false),
            rightY = NONE,
            mouseX = NONE,
            mouseY = NONE
        )

        fun fromJson(text: String): GyroConfig {
            return try {
                parse(JSONObject(text))
            } catch (_: Exception) {
                DEFAULT
            }
        }

        private fun parse(json: JSONObject): GyroConfig {
            val neutral = if (json.has("neutralAzimuth")) {
                GyroNeutral(
                    json.getDouble("neutralAzimuth").toFloat(),
                    json.getDouble("neutralPitch").toFloat(),
                    json.getDouble("neutralRoll").toFloat(),
                    json.getInt("neutralRotation"),
                    neutralMatrix(json),
                    neutralGravity(json)
                )
            } else {
                null
            }
            if (json.has("leftX")) {
                return GyroConfig(
                    enabled = json.optBoolean("enabled", false),
                    mode = json.optString("mode", "hold").ifMode(),
                    neutral = neutral,
                    deadzone = json.optDouble("deadzone", 0.12).toFloat().coerceIn(0f, 0.9f),
                    holdDegreesX = axisDegrees(json, "holdDegreesX", "holdDegrees", 25.0, 5f, 90f),
                    holdDegreesY = axisDegrees(json, "holdDegreesY", "holdDegrees", 25.0, 5f, 90f),
                    rateDegreesX = axisDegrees(json, "rateDegreesX", "rateDegrees", 120.0, 20f, 360f),
                    rateDegreesY = axisDegrees(json, "rateDegreesY", "rateDegrees", 120.0, 20f, 360f),
                    stickCurve = stickCurve(json),
                    rollPositive = rangeEnd(json, "rollPositive"),
                    rollNegative = rangeEnd(json, "rollNegative"),
                    pitchPositive = rangeEnd(json, "pitchPositive"),
                    pitchNegative = rangeEnd(json, "pitchNegative"),
                    yawPositive = rangeEnd(json, "yawPositive"),
                    yawNegative = rangeEnd(json, "yawNegative"),
                    leftX = parseAxis(json.optJSONObject("leftX")),
                    leftY = parseAxis(json.optJSONObject("leftY")),
                    rightX = parseAxis(json.optJSONObject("rightX")),
                    rightY = parseAxis(json.optJSONObject("rightY")),
                    mouseX = parseAxis(json.optJSONObject("mouseX")),
                    mouseY = parseAxis(json.optJSONObject("mouseY"))
                )
            }
            return fromLegacy(json, neutral)
        }

        /** Older cards stored one target and two axes. Those two axes move to that target. */
        private fun fromLegacy(json: JSONObject, neutral: GyroNeutral?): GyroConfig {
            val x = parseAxis(json.optJSONObject("x"), "roll")
            val y = parseAxis(json.optJSONObject("y"), "pitch")
            val legacyX = json.optJSONObject("x")
            val deadzone = legacyX?.optDouble("deadzone", 0.12)?.toFloat()?.coerceIn(0f, 0.9f) ?: 0.12f
            val hold = legacyX?.optDouble("holdDegrees", 25.0)?.toFloat()?.coerceIn(5f, 90f) ?: 25f
            val rate = legacyX?.optDouble("rateDegrees", 120.0)?.toFloat()?.coerceIn(20f, 360f) ?: 120f
            val target = json.optString("target", "left")
            return GyroConfig(
                enabled = json.optBoolean("enabled", false),
                mode = json.optString("mode", "hold").ifMode(),
                neutral = neutral,
                deadzone = deadzone,
                holdDegreesX = hold,
                holdDegreesY = hold,
                rateDegreesX = rate,
                rateDegreesY = rate,
                stickCurve = stickCurve(json),
                leftX = if (target == "left") x else NONE,
                leftY = if (target == "left") y else NONE,
                rightX = if (target == "right") x else NONE,
                rightY = if (target == "right") y else NONE,
                mouseX = if (target == "mouse") x else NONE,
                mouseY = if (target == "mouse") y else NONE
            )
        }

        private fun rangeEnd(json: JSONObject, key: String): Float {
            return json.optDouble(key, 0.0).toFloat().coerceIn(0f, 90f)
        }

        private fun stickCurve(json: JSONObject): Float {
            val tenths = (json.optDouble("stickCurve", GyroMath.HOLD_STICK_CURVE.toDouble()) * 10.0)
                .roundToInt()
                .coerceIn(5, 30)
            return tenths / 10f
        }

        private fun axisDegrees(
            json: JSONObject,
            key: String,
            shared: String,
            fallback: Double,
            min: Float,
            max: Float
        ): Float {
            val value = if (json.has(key)) json.getDouble(key) else json.optDouble(shared, fallback)
            return value.toFloat().coerceIn(min, max)
        }

        private fun neutralGravity(json: JSONObject): FloatArray? {
            val rows = json.optJSONArray("neutralGravity") ?: return null
            if (rows.length() != 3) return null
            return FloatArray(3) { rows.getDouble(it).toFloat() }
        }

        private fun neutralMatrix(json: JSONObject): FloatArray? {
            val rows = json.optJSONArray("neutralMatrix") ?: return null
            if (rows.length() != 9) return null
            return FloatArray(9) { rows.getDouble(it).toFloat() }
        }

        private fun parseAxis(json: JSONObject?, fallback: String = "none"): GyroAxis {
            if (json == null) return GyroAxis(fallback, false)
            return GyroAxis(
                source = json.optString("source", fallback).ifSource(),
                invert = json.optBoolean("invert", false)
            )
        }

        private fun String.ifMode(): String = if (this == "rate") this else "hold"
        private fun String.ifSource(): String =
            if (this == "roll" || this == "pitch" || this == "yaw" || this == "none") this else "none"
    }
}

private fun GyroAxis.toJson(): JSONObject {
    return JSONObject()
        .put("source", source)
        .put("invert", invert)
}

/** Per-profile gyro settings. Kept out of the .icp profile file. */
internal class GyroStore(context: Context) {
    private val dir = File(context.filesDir, "gyro")

    fun load(profileId: Int): GyroConfig {
        val file = file(profileId)
        if (!file.isFile) return GyroConfig.DEFAULT
        return GyroConfig.fromJson(file.readText())
    }

    fun save(profileId: Int, config: GyroConfig) {
        if (profileId <= 0) return
        dir.mkdirs()
        file(profileId).writeText(config.toJson().toString())
    }

    fun delete(profileId: Int) {
        if (profileId <= 0) return
        file(profileId).delete()
    }

    private fun file(profileId: Int) = File(dir, "$profileId.json")
}
