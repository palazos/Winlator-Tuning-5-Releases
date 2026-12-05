package com.winlator.cmod.gyro

import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog

/** Center pose, then each stick direction. The recorded angle is that side's full lock. */
internal object GyroCalibrateDialog {
    private const val TAG = "WinlatorGyro"
    private const val TAKE = 8

    fun show(context: Context, config: GyroConfig, rotation: () -> Int, onResult: (GyroConfig) -> Unit) {
        val sources = config.stickSources()
        if (sources.isEmpty()) {
            notice(context, context.gyroString("gyro_cal_need_stick"))
            return
        }
        val steps = GyroMath.calibrationSteps(sources)
        val capture = GyroCapture(context)
        var working = config
        var index = 0
        var pending = 0
        val degreesBucket = ArrayList<Float>()
        val gravityBucket = ArrayList<FloatArray>()
        var closed = false

        val title = text(context, context.gyroString("gyro_calibrate"), 15f, "onSurface", bold = true)
        val instruction = text(context, "", 13f, "onSurface", bold = false)
        val reading = text(context, "", 16f, "onSurface", bold = false)
        val note = text(context, "", 12f, "onSurfaceVariant", bold = false)
        reading.gravity = Gravity.CENTER_HORIZONTAL
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(context, 16)
            setPadding(pad, pad, pad, dp(context, 4))
            addView(title)
            addView(instruction, gap(context, 8))
            addView(reading, gap(context, 6))
            addView(note, gap(context, 4))
        }

        val dialog = AlertDialog.Builder(context)
            .setView(body)
            .setPositiveButton(context.gyroString("gyro_cal_use"), null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        fun step(): String = steps[index]
        fun component(degrees: FloatArray): Float {
            val current = step()
            return when {
                current.startsWith("yaw") -> degrees[0]
                current.startsWith("pitch") -> degrees[1]
                current.startsWith("roll") -> degrees[2]
                else -> 0f
            }
        }
        fun showStep() {
            val current = step()
            val key = when (current) {
                "center" -> "gyro_cal_center"
                "roll+" -> "gyro_cal_roll_pos"
                "roll-" -> "gyro_cal_roll_neg"
                "pitch+" -> "gyro_cal_pitch_pos"
                "pitch-" -> "gyro_cal_pitch_neg"
                "yaw+" -> "gyro_cal_yaw_pos"
                else -> "gyro_cal_yaw_neg"
            }
            instruction.text = context.gyroString(key)
            note.text = ""
            reading.text = context.gyroString("gyro_cal_wait")
        }
        fun finish() {
            if (closed) return
            closed = true
            capture.stop()
            Log.i(
                TAG,
                "Calibrated roll ${working.rollPositive}/${working.rollNegative} " +
                    "pitch ${working.pitchPositive}/${working.pitchNegative} " +
                    "yaw ${working.yawPositive}/${working.yawNegative}"
            )
            onResult(working)
            dialog.dismiss()
        }

        dialog.setOnShowListener {
            roundPanel(dialog, context)
            styleButton(dialog.getButton(AlertDialog.BUTTON_POSITIVE), context)
            styleButton(dialog.getButton(AlertDialog.BUTTON_NEGATIVE), context)
            val button = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            button.setOnClickListener {
                if (pending > 0) return@setOnClickListener
                pending = TAKE
                degreesBucket.clear()
                gravityBucket.clear()
                note.text = context.gyroString("gyro_cal_hold")
            }
        }
        dialog.setOnDismissListener {
            closed = true
            capture.stop()
        }
        showStep()
        capture.start(rotation) { degrees, gravity ->
            if (closed || index >= steps.size) return@start
            val current = step()
            if (current == "center") {
                reading.text = context.gyroString("gyro_cal_hold_still")
            } else {
                reading.text = "${component(degrees).toInt()}°"
            }
            if (pending <= 0) return@start
            degreesBucket.add(component(degrees))
            gravityBucket.add(gravity.copyOf())
            pending--
            if (pending > 0) return@start
            if (current == "center") {
                val average = GyroMath.averageGravity(gravityBucket)
                if (average == null) {
                    note.text = context.gyroString("gyro_cal_small")
                    return@start
                }
                capture.setNeutral(average)
                working = working.copy(
                    neutral = GyroNeutral(0f, 0f, 0f, rotation(), gravity = average)
                )
            } else {
                val positive = current.endsWith("+")
                val magnitude = GyroMath.meanMatchingSign(degreesBucket, positive)
                if (magnitude == null) {
                    note.text = context.gyroString("gyro_cal_small")
                    return@start
                }
                val source = current.substringBefore("+").substringBefore("-")
                working = working.withRange(source, positive, magnitude)
            }
            index++
            if (index >= steps.size) finish() else showStep()
        }
        dialog.show()
    }

    private fun notice(context: Context, message: String) {
        val body = text(context, message, 13f, "onSurface", bold = false).apply {
            val pad = dp(context, 16)
            setPadding(pad, pad, pad, dp(context, 4))
        }
        val dialog = AlertDialog.Builder(context)
            .setView(body)
            .setPositiveButton(android.R.string.ok, null)
            .create()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.setOnShowListener {
            roundPanel(dialog, context)
            styleButton(dialog.getButton(AlertDialog.BUTTON_POSITIVE), context)
        }
        dialog.show()
    }

    private fun text(context: Context, value: String, size: Float, color: String, bold: Boolean): TextView {
        return TextView(context).apply {
            text = value
            setTextColor(themeColor(context, color))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }
    }

    private fun gap(context: Context, top: Int): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(context, top) }
    }

    private fun roundPanel(dialog: AlertDialog, context: Context) {
        val radius = 16f * context.resources.displayMetrics.density
        val panelView = dialog.findViewById<View>(androidx.appcompat.R.id.parentPanel) ?: return
        panelView.background = rounded(
            context,
            themeColor(context, "surface"),
            16f,
            themeColor(context, "outlineVariant")
        )
        panelView.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radius)
            }
        }
        panelView.clipToOutline = true
    }

    private fun styleButton(button: Button?, context: Context) {
        button ?: return
        button.isAllCaps = false
        button.setTextColor(themeColor(context, "onSurface"))
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        button.typeface = Typeface.DEFAULT
    }

    private fun rounded(context: Context, color: Int, radiusDp: Float, stroke: Int): GradientDrawable {
        return GradientDrawable().apply {
            cornerRadius = radiusDp * context.resources.displayMetrics.density
            setColor(color)
            setStroke(dp(context, 1), stroke)
        }
    }

    private fun dp(context: Context, value: Int): Int {
        return (value * context.resources.displayMetrics.density).toInt()
    }

    private fun themeColor(context: Context, name: String): Int {
        return try {
            val theme = Class.forName("com.winlator.cmod.ui.theme.WinlatorLegacyTheme")
            theme.getMethod(name, Context::class.java).invoke(null, context) as Int
        } catch (_: Exception) {
            val typed = TypedValue()
            if (context.theme.resolveAttribute(android.R.attr.textColorPrimary, typed, true)) typed.data else 0
        }
    }
}
