package com.winlator.cmod.controllerimproves

import android.app.Activity
import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.util.Base64
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import com.winlator.cmod.controllerimproves.api.VibrationWindowHost

/**
 * Replaces the shell's slot checklist. The shell still stores which players are enabled.
 */
internal object VibrationDialog {
    fun show(activity: Activity, host: VibrationWindowHost) {
        val background = color(activity, "ingameSidebarBackground", Color.BLACK)
        val onSurface = color(activity, "ingameSidebarOnSurface", Color.WHITE)
        val muted = color(activity, "ingameSidebarOnSurfaceVariant", 0xFF858585.toInt())
        val outline = color(activity, "ingameSidebarOutline", 0xFF303030.toInt())
        val title = text(activity, "vibration", "Vibration")

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 16), dp(activity, 18), dp(activity, 16), dp(activity, 8))
            this.background = GradientDrawable().apply {
                cornerRadius = dp(activity, 18).toFloat()
                setColor(background)
                setStroke(dp(activity, 1), outline)
            }
        }
        root.addView(TextView(activity).apply {
            text = title
            setTextColor(onSurface)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setPadding(dp(activity, 8), 0, dp(activity, 8), dp(activity, 8))
        })

        val slots = host.connectedSlots()
        if (slots.isEmpty()) {
            root.addView(TextView(activity).apply {
                text = "No controller connected"
                setTextColor(muted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setPadding(dp(activity, 8), dp(activity, 8), dp(activity, 8), dp(activity, 8))
            })
        } else {
            for (slot in slots) {
                root.addView(playerRow(activity, host, slot, onSurface, muted))
            }
        }

        val divider = View(activity).apply {
            setBackgroundColor(outline)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 1)
            ).apply {
                topMargin = dp(activity, 12)
                marginStart = dp(activity, 8)
                marginEnd = dp(activity, 8)
            }
        }
        root.addView(divider)

        val percent = TextView(activity).apply {
            setTextColor(onSurface)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            text = "${GamepadRumble.strength()}%"
        }
        val labelRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(activity, 8), dp(activity, 14), dp(activity, 8), 0)
            addView(TextView(activity).apply {
                text = "Intensity"
                setTextColor(onSurface)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(percent)
        }
        root.addView(labelRow)
        root.addView(SeekBar(activity).apply {
            max = 100
            progress = GamepadRumble.strength()
            progressTintList = android.content.res.ColorStateList.valueOf(onSurface)
            thumbTintList = android.content.res.ColorStateList.valueOf(onSurface)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    percent.text = "$value%"
                    if (fromUser) GamepadRumble.saveStrength(activity, value)
                }
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) {}
            })
        })

        root.addView(TextView(activity).apply {
            text = text(activity, "ok", "OK")
            setTextColor(onSurface)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.END
            setPadding(dp(activity, 12), dp(activity, 12), dp(activity, 8), dp(activity, 8))
            isClickable = true
            isFocusable = true
        }.also { button ->
            // Wired after the dialog exists.
            button.tag = "ok"
        })

        val dialog = Dialog(activity)
        dialog.setContentView(root)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        root.findViewWithTag<TextView>("ok").setOnClickListener { dialog.dismiss() }
        val width = dp(activity, 300)
        dialog.setOnShowListener {
            dialog.window?.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        dialog.show()
    }

    private fun playerRow(
        activity: Activity,
        host: VibrationWindowHost,
        slot: Int,
        onSurface: Int,
        muted: Int
    ): View {
        val enabled = host.isVibrationEnabled(slot)
        val mark = VibrationMark(activity).apply {
            layoutParams = LinearLayout.LayoutParams(dp(activity, 46), dp(activity, 36))
            vibrating = enabled
            ink = if (enabled) onSurface else muted
        }
        val label = TextView(activity).apply {
            text = "Player ${slot + 1}"
            setTextColor(if (enabled) onSurface else muted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(dp(activity, 14), 0, 0, 0)
        }
        return LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(activity, 52)
            setPadding(dp(activity, 8), 0, dp(activity, 8), 0)
            isClickable = true
            isFocusable = true
            contentDescription = "Player ${slot + 1}"
            addView(mark)
            addView(label)
            setOnClickListener {
                val next = !mark.vibrating
                host.setVibrationEnabled(slot, next)
                mark.vibrating = next
                mark.ink = if (next) onSurface else muted
                label.setTextColor(mark.ink)
            }
        }
    }

    private fun text(activity: Activity, name: String, fallback: String): String {
        val id = activity.resources.getIdentifier(name, "string", activity.packageName)
        return if (id != 0) activity.getString(id) else fallback
    }

    private fun color(activity: Activity, name: String, fallback: Int): Int {
        val id = activity.resources.getIdentifier(name, "attr", activity.packageName)
        if (id == 0) return fallback
        val value = TypedValue()
        return if (activity.theme.resolveAttribute(id, value, true)) value.data else fallback
    }

    private fun dp(activity: Activity, value: Int): Int {
        return (value * activity.resources.displayMetrics.density).toInt()
    }
}

/** The supplied controller glyph is black. It is tinted, with waves while that player is on. */
internal class VibrationMark(context: android.content.Context) : View(context) {
    var vibrating: Boolean = true
        set(value) {
            field = value
            invalidate()
        }
    var ink: Int = Color.WHITE
        set(value) {
            field = value
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        val bitmap = icon()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            colorFilter = PorterDuffColorFilter(ink, PorterDuff.Mode.SRC_IN)
        }
        val w = width.toFloat()
        val h = height.toFloat()
        val inset = w * 0.22f
        canvas.drawBitmap(bitmap, null, RectF(inset, h * 0.08f, w - inset, h * 0.92f), paint)
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink
            style = Paint.Style.STROKE
            strokeWidth = h * 0.045f
            strokeCap = Paint.Cap.ROUND
        }
        if (vibrating) {
            canvas.drawArc(RectF(w * 0.02f, h * 0.30f, w * 0.24f, h * 0.70f), 90f, 180f, false, stroke)
            canvas.drawArc(RectF(-w * 0.04f, h * 0.18f, w * 0.16f, h * 0.82f), 90f, 180f, false, stroke)
            canvas.drawArc(RectF(w * 0.76f, h * 0.30f, w * 0.98f, h * 0.70f), 270f, 180f, false, stroke)
            canvas.drawArc(RectF(w * 0.84f, h * 0.18f, w * 1.04f, h * 0.82f), 270f, 180f, false, stroke)
        } else {
            canvas.drawLine(w * 0.16f, h * 0.84f, w * 0.84f, h * 0.16f, stroke)
        }
    }

    private companion object {
        private const val ICON =
            "iVBORw0KGgoAAAANSUhEUgAAADIAAAAyCAYAAAAeP4ixAAAACXBIWXMAAAsTAAALEwEAmpwYAAACp0lEQVR4nO2ZzWsUQRDFf9moaIzGQ3KJf4qyBgUVEcFAhOjRg6JETxqzIniIGBESNAc96CXHeA/Bk3hRYfEj+A2JB0UFcRVBMRpp6VALY7M9X9nuHaEfvMPOVNW8t1vT01MLAQEBAQEFxRqgDBwGhoBdHq65Gzgp1yyLhtzYBFwFvgHK4B6gHzgBXASmgNtAFZgD5oEPQA34I6zJsXmJqUrOlNTQtfqltnk9reGKaMqM0w0KtpqnshhYDdwvgGhl4T3RmIihAohVCTyWZGId8LEAQlUC3wNr44wcL4BIBYwA64FKTMwRm4k24IUlqU9itnsy0inX2xAT89RmpByT1C0xPZ6MVMTM2YS4rY2M3DSCvgKTwCwwKjEX5POknPfRTiMxbXbDNKGXs89G0FjkvDbyRIzUMeapnTpj2uwTsCpqZGeDINPIY8PIJU/tVElosx1RI+MNAr7I8dmIgVH5PO6gtdK2k8nLUSPVhOD6zd7tUHzadjL5oG5iI7CUEKyXXeRnLNKqpYDfYtjbs8El+5B9S94Ci7JL7hUOyzFXecrCo8g+P28BLcDEsMM8ZeEEsgrlLaC/TRO9DvOUhTPI21ozjWx2mKcsfKQLLDS5tc44zFMW6tfn5cd83gKLIirPzZ4nT1moPayoQFH4kxQPw/+BS9rIjwIIWSm/43jz54s1cg4b9EO0i+ajS4aCeYYRvMyYpN/r23GH9pjZgY3PdeLdjEmDuMdgRk13dNKtDAnPgJIHI6WMO47prJvGA/jDQAZd+r7iUMrgOU+/Rh0lGXikbvcO4E2KYD3y9439KXQtiIdlbJNXxrjdpZ5E+kYb8DBG1y8ZLP4DPbV7Z0nYR+uw16LpLbDFltQh98x1WZZfAedpPc4Br0XTNeCg/HMQEBAQEEBL8Rf1mchRIlpYXgAAAABJRU5ErkJggg=="

        private var bitmap: Bitmap? = null

        fun icon(): Bitmap {
            bitmap?.let { return it }
            val bytes = Base64.decode(ICON, Base64.DEFAULT)
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            bitmap = decoded
            return decoded
        }
    }
}
