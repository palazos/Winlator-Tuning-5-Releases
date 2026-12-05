package com.winlator.cmod.gyro

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.text.TextUtils
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView

internal class GyroProfileCard private constructor(
    context: Context,
    private var config: GyroConfig,
    private val callbacks: Callbacks
) : LinearLayout(context) {

    interface Callbacks {
        fun onChanged(config: GyroConfig)
        fun onRecalibrate(rotation: Int, accept: (GyroNeutral) -> Unit)
    }

    private var binding = true
    private val holdButton: Button
    private val rateButton: Button
    private val deadzoneLabel: TextView
    private val horizontalLabel: TextView
    private val verticalLabel: TextView
    private val curveLabel: TextView
    private val rangeLabel: TextView
    private val deadzoneBar: SeekBar
    private val horizontalBar: SeekBar
    private val verticalBar: SeekBar
    private val curveBar: SeekBar
    private val details: LinearLayout
    init {
        orientation = VERTICAL
        val pad = dp(14)
        setPadding(pad, pad, pad, pad)
        background = rounded(themeColor("surface"), 16f, themeColor("outlineVariant"))

        val head = row()
        head.addView(title(context.gyroString("gyro_title")), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        head.addView(switch(context.gyroString("gyro_enabled"), config.enabled) { enabled ->
            config = config.copy(enabled = enabled)
            showDetails()
            callbacks.onChanged(config)
        })
        addView(head)
        details = LinearLayout(context).apply { orientation = VERTICAL }
        addView(details)
        details.addView(recommendation(), MarginLayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(12)
        })

        val modes = row()
        modes.setPadding(0, dp(12), 0, 0)
        holdButton = modeButton(context.gyroString("gyro_mode_hold"))
        rateButton = modeButton(context.gyroString("gyro_mode_rate"))
        modes.addView(holdButton, LayoutParams(0, dp(40), 1f))
        modes.addView(gap(8))
        modes.addView(rateButton, LayoutParams(0, dp(40), 1f))
        details.addView(modes)
        holdButton.setOnClickListener { setMode("hold") }
        rateButton.setOnClickListener { setMode("rate") }

        val devices = row()
        devices.setPadding(0, dp(14), 0, 0)
        devices.addView(deviceHeader("gyro_col_left", "Left", 0), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        devices.addView(gap(6))
        devices.addView(deviceHeader("gyro_col_right", "Right", 1), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        devices.addView(gap(6))
        devices.addView(deviceHeader("gyro_col_mouse", "Mouse", 2), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        details.addView(devices)
        addAxisBand("X", listOf("leftX", "rightX", "mouseX"))
        addAxisBand("Y", listOf("leftY", "rightY", "mouseY"))

        deadzoneLabel = label("")
        horizontalLabel = label("")
        verticalLabel = label("")
        curveLabel = label("")
        rangeLabel = label("")
        deadzoneBar = seekBar()
        horizontalBar = seekBar()
        verticalBar = seekBar()
        curveBar = seekBar()
        details.addView(deadzoneLabel)
        details.addView(deadzoneBar)
        details.addView(horizontalLabel)
        details.addView(horizontalBar)
        details.addView(verticalLabel)
        details.addView(verticalBar)
        details.addView(curveLabel)
        details.addView(curveBar)
        details.addView(rangeLabel)

        val calibrate = Button(context).apply {
            text = context.gyroString("gyro_calibrate")
            isAllCaps = false
            setTextColor(themeColor("onSurface"))
            background = rounded(themeColor("surfaceVariant"), 12f, themeColor("outlineVariant"))
            setOnClickListener {
                GyroCalibrateDialog.show(context, config, { windowRotation(context) }) { updated ->
                    config = updated
                    refreshLabels()
                    callbacks.onChanged(config)
                }
            }
        }
        details.addView(calibrate, MarginLayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
        })
        showDetails()

        paintMode()
        deadzoneBar.max = 50
        deadzoneBar.progress = (config.deadzone * 100f).toInt().coerceIn(0, 50)
        curveBar.max = GyroMath.curveSteps()
        curveBar.progress = GyroMath.curveProgress(config.stickCurve)
        showScale()
        binding = false

        deadzoneBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || binding) return
                config = config.copy(deadzone = progress / 100f)
                refreshLabels()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                if (!binding) callbacks.onChanged(config)
            }
        })
        horizontalBar.setOnSeekBarChangeListener(scaleListener(vertical = false))
        verticalBar.setOnSeekBarChangeListener(scaleListener(vertical = true))
        curveBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || binding) return
                config = config.copy(stickCurve = GyroMath.curveAt(progress))
                refreshLabels()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                if (!binding) callbacks.onChanged(config)
            }
        })
        refreshLabels()
    }

    private fun rangeText(name: String, positive: Float, negative: Float): String? {
        if (positive < GyroMath.MIN_LOCK_DEGREES && negative < GyroMath.MIN_LOCK_DEGREES) return null
        return "$name ${positive.toInt()}° / ${negative.toInt()}°"
    }

    private fun showDetails() {
        details.visibility = if (config.enabled) VISIBLE else GONE
    }

    private fun recommendation(): LinearLayout {
        val box = LinearLayout(context).apply {
            orientation = VERTICAL
            val pad = dp(12)
            setPadding(pad, pad, pad, pad)
            background = rounded(themeColor("background"), 12f, themeColor("outlineVariant"))
        }
        box.addView(noteText(context.gyroString("gyro_recommend_orientation"), bold = false, muted = false))
        val columns = row()
        columns.setPadding(0, dp(8), 0, 0)
        columns.addView(recommendColumn(
            context.gyroString("gyro_recommend_fps"),
            context.gyroString("gyro_recommend_fps_x"),
            context.gyroString("gyro_recommend_fps_y")
        ), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        columns.addView(gap(8))
        columns.addView(recommendColumn(
            context.gyroString("gyro_recommend_race"),
            context.gyroString("gyro_recommend_race_x"),
            context.gyroString("gyro_recommend_race_y")
        ), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        box.addView(columns)
        box.addView(noteText(context.gyroString("gyro_recommend_change"), bold = false, muted = true), MarginLayoutParams(
            LayoutParams.MATCH_PARENT,
            LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })
        return box
    }

    private fun recommendColumn(heading: String, x: String, y: String): LinearLayout {
        return LinearLayout(context).apply {
            orientation = VERTICAL
            addView(noteText(heading, bold = true, muted = false))
            addView(noteText(x, bold = false, muted = true))
            addView(noteText(y, bold = false, muted = true))
        }
    }

    private fun noteText(text: String, bold: Boolean, muted: Boolean): TextView {
        return TextView(context).apply {
            this.text = text
            setTextColor(themeColor(if (muted) "onSurfaceVariant" else "onSurface"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (bold) 13f else 12f)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }
    }

    private fun deviceHeader(titleName: String, fallback: String, kind: Int): LinearLayout {
        val column = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        column.addView(DeviceIcon(context, kind, themeColor("onSurface")), LayoutParams(dp(36), dp(36)))
        column.addView(TextView(context).apply {
            val resolved = context.gyroString(titleName)
            text = if (resolved == titleName) fallback else resolved
            setTextColor(themeColor("onSurfaceVariant"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            gravity = Gravity.CENTER_HORIZONTAL
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        })
        return column
    }

    /** One picker row for all three devices, then one Invert row, so the next axis stays level. */
    private fun addAxisBand(axisName: String, ids: List<String>) {
        val pickers = row()
        pickers.setPadding(0, dp(8), 0, 0)
        val inverts = row()
        val boxes = ArrayList<CheckBox>(ids.size)
        ids.forEachIndexed { index, id ->
            if (index > 0) {
                pickers.addView(gap(6))
                inverts.addView(gap(6))
            }
            pickers.addView(axisPicker(axisName, id) { refreshInvertBand(ids, boxes, inverts) }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            val box = invertBox(id)
            boxes.add(box)
            inverts.addView(box, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }
        details.addView(pickers)
        details.addView(inverts, MarginLayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(12)
            bottomMargin = dp(12)
        })
        refreshInvertBand(ids, boxes, inverts)
    }

    private fun refreshInvertBand(ids: List<String>, boxes: List<CheckBox>, band: View) {
        var any = false
        ids.forEachIndexed { index, id ->
            val active = config.axis(id).source != "none"
            boxes[index].visibility = if (active) VISIBLE else INVISIBLE
            if (active) any = true
        }
        band.visibility = if (any) VISIBLE else GONE
    }

    private fun axisPicker(axisName: String, id: String, onSource: () -> Unit): LinearLayout {
        val spinner = spinner()
        select(spinner, config.axis(id).source)
        spinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, itemId: Long) {
                if (binding) return
                config = config.withAxis(id, config.axis(id).copy(source = SOURCES[position]))
                onSource()
                callbacks.onChanged(config)
            }

            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
        }
        val line = row()
        line.addView(TextView(context).apply {
            text = axisName
            setTextColor(themeColor("onSurfaceVariant"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        })
        line.addView(spinner, LayoutParams(0, dp(28), 1f))
        return line
    }

    private fun invertBox(id: String): CheckBox {
        return CheckBox(context).apply {
            text = context.gyroString("gyro_invert")
            setTextColor(themeColor("onSurface"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            isChecked = config.axis(id).invert
            minimumWidth = 0
            minimumHeight = 0
            minWidth = 0
            minHeight = 0
            setPadding(0, 0, 0, 0)
            setOnCheckedChangeListener { _, checked ->
                if (binding) return@setOnCheckedChangeListener
                config = config.withAxis(id, config.axis(id).copy(invert = checked))
                callbacks.onChanged(config)
            }
        }
    }

    private fun setMode(mode: String) {
        if (binding || config.mode == mode) return
        config = config.copy(mode = mode)
        paintMode()
        showScale()
        callbacks.onChanged(config)
    }

    private fun paintMode() {
        styleMode(holdButton, !config.rate)
        styleMode(rateButton, config.rate)
    }

    private fun styleMode(button: Button, selected: Boolean) {
        button.background = rounded(
            themeColor("surfaceVariant"),
            12f,
            themeColor(if (selected) "onSurface" else "outlineVariant")
        )
    }

    private fun scaleListener(vertical: Boolean): SeekBar.OnSeekBarChangeListener {
        return object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || binding) return
                config = if (config.rate) {
                    val degrees = 360f - progress
                    if (vertical) config.copy(rateDegreesY = degrees) else config.copy(rateDegreesX = degrees)
                } else {
                    val degrees = 90f - progress
                    if (vertical) config.copy(holdDegreesY = degrees) else config.copy(holdDegreesX = degrees)
                }
                refreshLabels()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                if (!binding) callbacks.onChanged(config)
            }
        }
    }

    private fun showScale() {
        val max = if (config.rate) 340 else 85
        val full = if (config.rate) 360f else 90f
        horizontalBar.max = max
        verticalBar.max = max
        val horizontal = if (config.rate) config.rateDegreesX else config.holdDegreesX
        val vertical = if (config.rate) config.rateDegreesY else config.holdDegreesY
        horizontalBar.progress = (full - horizontal).toInt().coerceIn(0, max)
        verticalBar.progress = (full - vertical).toInt().coerceIn(0, max)
        refreshLabels()
    }

    private fun refreshLabels() {
        deadzoneLabel.text = "${context.gyroString("gyro_deadzone")} ${(config.deadzone * 100f).toInt()}%"
        val horizontal = if (config.rate) config.rateDegreesX else config.holdDegreesX
        val vertical = if (config.rate) config.rateDegreesY else config.holdDegreesY
        horizontalLabel.text = "Sensitivity X ${GyroMath.sensitivity(config.rate, horizontal)}"
        verticalLabel.text = "Sensitivity Y ${GyroMath.sensitivity(config.rate, vertical)}"
        curveLabel.text = "${context.gyroString("gyro_curve")} ${GyroMath.curveText(config.stickCurve)}"
        val recorded = listOfNotNull(
            rangeText("Roll", config.rollPositive, config.rollNegative),
            rangeText("Pitch", config.pitchPositive, config.pitchNegative),
            rangeText("Yaw", config.yawPositive, config.yawNegative)
        ).joinToString("\n")
        rangeLabel.text = recorded
        rangeLabel.visibility = if (recorded.isEmpty()) GONE else VISIBLE
    }

    private fun row(): LinearLayout {
        return LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
    }

    private fun gap(dp: Int): View {
        return View(context).apply {
            layoutParams = LayoutParams(dp(dp), 1)
        }
    }

    private fun title(text: String): TextView {
        return TextView(context).apply {
            this.text = text
            setTextColor(themeColor("onSurface"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        }
    }

    private fun label(text: String): TextView {
        return TextView(context).apply {
            this.text = text
            setTextColor(themeColor("onSurfaceVariant"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            val params = MarginLayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            params.topMargin = dp(10)
            layoutParams = params
        }
    }

    private fun switch(text: String, checked: Boolean, onChecked: (Boolean) -> Unit): Switch {
        return Switch(context).apply {
            this.text = text
            isChecked = checked
            setTextColor(themeColor("onSurface"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setOnCheckedChangeListener { _, value ->
                if (!binding) onChecked(value)
            }
        }
    }

    private fun modeButton(text: String): Button {
        return Button(context).apply {
            this.text = text
            isAllCaps = false
            setTextColor(themeColor("onSurface"))
        }
    }

    private fun spinner(): Spinner {
        val labels = listOf(
            context.gyroString("gyro_source_none"),
            context.gyroString("gyro_source_roll"),
            context.gyroString("gyro_source_pitch"),
            context.gyroString("gyro_source_yaw")
        )
        return Spinner(context).apply {
            background = rounded(themeColor("surfaceVariant"), 8f, themeColor("outlineVariant"))
            setPopupBackgroundDrawable(rounded(themeColor("surface"), 12f, themeColor("outlineVariant")))
            minimumWidth = 0
            minimumHeight = dp(28)
            setPadding(0, 0, 0, 0)
            adapter = object : ArrayAdapter<String>(context, android.R.layout.simple_spinner_item, labels) {
                override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup): View {
                    return compact(convertView, position, false)
                }

                override fun getDropDownView(position: Int, convertView: View?, parent: android.view.ViewGroup): View {
                    return compact(convertView, position, true)
                }

                private fun compact(convertView: View?, position: Int, dropdown: Boolean): TextView {
                    val text = (convertView as? TextView) ?: TextView(context)
                    text.text = getItem(position)
                    text.setTextColor(themeColor("onSurface"))
                    text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    text.maxLines = 1
                    text.ellipsize = TextUtils.TruncateAt.END
                    text.gravity = Gravity.CENTER_VERTICAL
                    text.setPadding(dp(6), 0, dp(14), 0)
                    if (dropdown) text.setBackgroundColor(themeColor("surface"))
                    text.layoutParams = android.widget.AbsListView.LayoutParams(
                        LayoutParams.MATCH_PARENT,
                        dp(if (dropdown) 36 else 28)
                    )
                    return text
                }
            }
        }
    }

    private fun seekBar(): SeekBar {
        return SeekBar(context).apply {
            max = 50
            progressTintList = ColorStateList.valueOf(themeColor("primary"))
            progressBackgroundTintList = ColorStateList.valueOf(themeColor("surfaceVariant"))
        }
    }

    private fun select(spinner: Spinner, source: String) {
        val index = SOURCES.indexOf(source).coerceAtLeast(0)
        spinner.setSelection(index)
    }

    private fun rounded(color: Int, radiusDp: Float, stroke: Int): GradientDrawable {
        return GradientDrawable().apply {
            cornerRadius = dp(radiusDp)
            setColor(color)
            setStroke(dp(1), stroke)
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun dp(value: Float): Float = value * resources.displayMetrics.density

    private fun themeColor(name: String): Int {
        return try {
            val theme = Class.forName("com.winlator.cmod.ui.theme.WinlatorLegacyTheme")
            theme.getMethod(name, Context::class.java).invoke(null, context) as Int
        } catch (_: Exception) {
            attrColor(android.R.attr.colorBackground)
        }
    }

    private fun attrColor(attr: Int): Int {
        val typed = TypedValue()
        return if (context.theme.resolveAttribute(attr, typed, true) && typed.resourceId != 0) {
            context.getColor(typed.resourceId)
        } else {
            typed.data
        }
    }

    companion object {
        private val SOURCES = listOf("none", "roll", "pitch", "yaw")

        fun create(context: Context, config: GyroConfig, callbacks: Callbacks): GyroProfileCard {
            return GyroProfileCard(context, config, callbacks)
        }

        fun windowRotation(context: Context): Int {
            val window = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            @Suppress("DEPRECATION")
            return window.defaultDisplay?.rotation ?: android.view.Surface.ROTATION_0
        }
    }
}

private class DeviceIcon(context: Context, private val kind: Int, color: Int) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val size = (36 * resources.displayMetrics.density).toInt()
        setMeasuredDimension(size, size)
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val radius = width * 0.34f
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = width * 0.06f
        if (kind == 2) {
            val left = width * 0.32f
            val top = height * 0.16f
            canvas.drawRoundRect(left, top, width - left, height * 0.84f, radius, radius, paint)
            canvas.drawLine(cx, top, cx, height * 0.42f, paint)
            return
        }
        canvas.drawCircle(cx, cy, radius, paint)
        paint.style = Paint.Style.FILL
        paint.textAlign = Paint.Align.CENTER
        paint.typeface = Typeface.DEFAULT_BOLD
        paint.textSize = radius * 1.15f
        val letter = if (kind == 0) "L" else "R"
        val metrics = paint.fontMetrics
        canvas.drawText(letter, cx, cy - (metrics.ascent + metrics.descent) / 2f, paint)
    }
}

internal fun Context.gyroString(name: String): String {
    val id = resources.getIdentifier(name, "string", packageName)
    return if (id != 0) getString(id) else name
}
