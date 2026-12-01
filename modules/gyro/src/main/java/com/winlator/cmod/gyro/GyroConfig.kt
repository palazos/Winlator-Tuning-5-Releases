package com.winlator.cmod.gyro

import android.content.Context
import org.json.JSONObject
import java.io.File

internal data class GyroAxis(val source: String, val invert: Boolean)

internal data class GyroNeutral(
    val azimuth: Float,
    val pitch: Float,
    val roll: Float,
    val rotation: Int
)

internal data class GyroConfig(
    val enabled: Boolean,
    val mode: String,
    val neutral: GyroNeutral?,
    val deadzone: Float,
    val holdDegrees: Float,
    val rateDegrees: Float,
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
        json.put("holdDegrees", holdDegrees.toDouble())
        json.put("rateDegrees", rateDegrees.toDouble())
        val zero = neutral
        if (zero != null) {
            json.put("neutralAzimuth", zero.azimuth.toDouble())
            json.put("neutralPitch", zero.pitch.toDouble())
            json.put("neutralRoll", zero.roll.toDouble())
            json.put("neutralRotation", zero.rotation)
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
            holdDegrees = 25f,
            rateDegrees = 120f,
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
                    json.getInt("neutralRotation")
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
                    holdDegrees = json.optDouble("holdDegrees", 25.0).toFloat().coerceIn(5f, 90f),
                    rateDegrees = json.optDouble("rateDegrees", 120.0).toFloat().coerceIn(20f, 360f),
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
                holdDegrees = hold,
                rateDegrees = rate,
                leftX = if (target == "left") x else NONE,
                leftY = if (target == "left") y else NONE,
                rightX = if (target == "right") x else NONE,
                rightY = if (target == "right") y else NONE,
                mouseX = if (target == "mouse") x else NONE,
                mouseY = if (target == "mouse") y else NONE
            )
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
