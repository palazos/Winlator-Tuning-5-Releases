package com.winlator.cmod.gyro

import android.content.Context
import org.json.JSONObject
import java.io.File

internal data class GyroAxis(
    val source: String,
    val invert: Boolean,
    val deadzone: Float,
    val holdDegrees: Float,
    val rateDegrees: Float
)

internal data class GyroNeutral(
    val azimuth: Float,
    val pitch: Float,
    val roll: Float,
    val rotation: Int
)

internal data class GyroConfig(
    val enabled: Boolean,
    val target: String,
    val mode: String,
    val neutral: GyroNeutral?,
    val x: GyroAxis,
    val y: GyroAxis
) {
    val rate: Boolean get() = mode == "rate"

    fun toJson(): JSONObject {
        val json = JSONObject()
        json.put("enabled", enabled)
        json.put("target", target)
        json.put("mode", mode)
        val zero = neutral
        if (zero != null) {
            json.put("neutralAzimuth", zero.azimuth.toDouble())
            json.put("neutralPitch", zero.pitch.toDouble())
            json.put("neutralRoll", zero.roll.toDouble())
            json.put("neutralRotation", zero.rotation)
        }
        json.put("x", x.toJson())
        json.put("y", y.toJson())
        return json
    }

    companion object {
        val DEFAULT = GyroConfig(
            enabled = false,
            target = "left",
            mode = "hold",
            neutral = null,
            x = GyroAxis("roll", false, 0.12f, 25f, 120f),
            y = GyroAxis("pitch", false, 0.12f, 25f, 120f)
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
            return GyroConfig(
                enabled = json.optBoolean("enabled", false),
                target = json.optString("target", "left").ifTarget(),
                mode = json.optString("mode", "hold").ifMode(),
                neutral = neutral,
                x = parseAxis(json.optJSONObject("x"), "roll"),
                y = parseAxis(json.optJSONObject("y"), "pitch")
            )
        }

        private fun parseAxis(json: JSONObject?, fallbackSource: String): GyroAxis {
            if (json == null) return GyroAxis(fallbackSource, false, 0.12f, 25f, 120f)
            return GyroAxis(
                source = json.optString("source", fallbackSource).ifSource(),
                invert = json.optBoolean("invert", false),
                deadzone = json.optDouble("deadzone", 0.12).toFloat().coerceIn(0f, 0.9f),
                holdDegrees = json.optDouble("holdDegrees", 25.0).toFloat().coerceIn(5f, 90f),
                rateDegrees = json.optDouble("rateDegrees", 120.0).toFloat().coerceIn(20f, 360f)
            )
        }

        private fun String.ifTarget(): String = if (this == "right" || this == "mouse") this else "left"
        private fun String.ifMode(): String = if (this == "rate") this else "hold"
        private fun String.ifSource(): String =
            if (this == "roll" || this == "pitch" || this == "yaw" || this == "none") this else "none"
    }
}

private fun GyroAxis.toJson(): JSONObject {
    return JSONObject()
        .put("source", source)
        .put("invert", invert)
        .put("deadzone", deadzone.toDouble())
        .put("holdDegrees", holdDegrees.toDouble())
        .put("rateDegrees", rateDegrees.toDouble())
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
