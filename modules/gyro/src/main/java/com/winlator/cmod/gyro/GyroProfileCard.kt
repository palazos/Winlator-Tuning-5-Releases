package com.winlator.cmod.gyro

import android.content.Context
import android.util.TypedValue
import android.view.View
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.graphics.drawable.GradientDrawable

internal class GyroProfileCard private constructor(
    context: Context,
    private var config: GyroConfig,
    private val callbacks: Callbacks
) : LinearLayout(context) {

    interface Callbacks {
        fun onChanged(config: GyroConfig)
        fun onRecalibrate(rotation: Int, accept: (GyroNeutral) -> Unit)
    }

    private var binding = false
    private val targetSpinner: Spinner
    private val modeSpinner: Spinner
    private val xSource: Spinner
    private val ySource: Spinner
    private val xInvert: Switch
    private val yInvert: Switch
    private val xDeadzone: SeekBar
    private val yDeadzone: SeekBar
    private val xScale: SeekBar
    private val yScale: SeekBar
    private val xDeadzoneLabel: TextView
    private val yDeadzoneLabel: TextView
    private val xScaleLabel: TextView
    private val yScaleLabel: TextView

    init {
        orientation = VERTICAL
        val pad = dp(14)
        setPadding(pad, pad, pad, pad)
        background = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(attrColor(android.R.attr.colorBackground))
            setStroke(dp(1), attrColor(android.R.attr.textColorSecondary))
        }

        addView(title(context.gyroString("gyro_title")))
        addView(switch(context.gyroString("gyro_enabled"), config.enabled) { enabled ->
            config = config.copy(enabled = enabled)
            callbacks.onChanged(config)
        })

        targetSpinner = spinner(listOf(
            context.gyroString("gyro_target_left"),
            context.gyroString("gyro_target_right"),
            context.gyroString("gyro_target_mouse")
        ))
        modeSpinner = spinner(listOf(
            context.gyroString("gyro_mode_hold"),
            context.gyroString("gyro_mode_rate")
        ))
        addView(label(context.gyroString("gyro_target")))
        addView(targetSpinner)
        addView(label(context.gyroString("gyro_mode")))
        addView(modeSpinner)

        val sources = listOf("none", "roll", "pitch", "yaw")
        val sourceLabels = listOf(
            context.gyroString("gyro_source_none"),
            context.gyroString("gyro_source_roll"),
            context.gyroString("gyro_source_pitch"),
            context.gyroString("gyro_source_yaw")
        )
        xSource = spinner(sourceLabels)
        ySource = spinner(sourceLabels)
        xInvert = switch(context.gyroString("gyro_invert"), config.x.invert) { invert ->
            config = config.copy(x = config.x.copy(invert = invert))
            callbacks.onChanged(config)
        }
        yInvert = switch(context.gyroString("gyro_invert"), config.y.invert) { invert ->
            config = config.copy(y = config.y.copy(invert = invert))
            callbacks.onChanged(config)
        }
        xDeadzoneLabel = label("")
        yDeadzoneLabel = label("")
        xScaleLabel = label("")
        yScaleLabel = label("")
        xDeadzone = seekBar()
        yDeadzone = seekBar()
        xScale = seekBar()
        yScale = seekBar()

        addView(label(context.gyroString("gyro_axis_x")))
        addView(xSource)
        addView(xInvert)
        addView(xDeadzoneLabel)
        addView(xDeadzone)
        addView(xScaleLabel)
        addView(xScale)
        addView(label(context.gyroString("gyro_axis_y")))
        addView(ySource)
        addView(yInvert)
        addView(yDeadzoneLabel)
        addView(yDeadzone)
        addView(yScaleLabel)
        addView(yScale)

        val recalibrate = Button(context).apply {
            text = context.gyroString("gyro_recalibrate")
            setOnClickListener {
                callbacks.onRecalibrate(windowRotation(context)) { neutral ->
                    config = config.copy(neutral = neutral)
                }
            }
        }
        addView(recalibrate, MarginLayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
        })

        binding = true
        select(targetSpinner, listOf("left", "right", "mouse"), config.target)
        select(modeSpinner, listOf("hold", "rate"), config.mode)
        select(xSource, sources, config.x.source)
        select(ySource, sources, config.y.source)
        bindAxis(xDeadzone, xScale, config.x)
        bindAxis(yDeadzone, yScale, config.y)
        refreshScaleLabels()
        binding = false

        targetSpinner.onItemSelectedListener = selected { index ->
            config = config.copy(target = listOf("left", "right", "mouse")[index])
            callbacks.onChanged(config)
        }
        modeSpinner.onItemSelectedListener = selected { index ->
            config = config.copy(mode = if (index == 1) "rate" else "hold")
            showScale(xScale, config.x)
            showScale(yScale, config.y)
            refreshScaleLabels()
            callbacks.onChanged(config)
        }
        xSource.onItemSelectedListener = selected { index ->
            config = config.copy(x = config.x.copy(source = sources[index]))
            callbacks.onChanged(config)
        }
        ySource.onItemSelectedListener = selected { index ->
            config = config.copy(y = config.y.copy(source = sources[index]))
            callbacks.onChanged(config)
        }
        xDeadzone.setOnSeekBarChangeListener(deadzoneListener { value ->
            config = config.copy(x = config.x.copy(deadzone = value))
            xDeadzoneLabel.text = deadzoneText(value)
        })
        yDeadzone.setOnSeekBarChangeListener(deadzoneListener { value ->
            config = config.copy(y = config.y.copy(deadzone = value))
            yDeadzoneLabel.text = deadzoneText(value)
        })
        xScale.setOnSeekBarChangeListener(scaleListener { hold, rate ->
            config = config.copy(x = config.x.copy(holdDegrees = hold, rateDegrees = rate))
            refreshScaleLabels()
        })
        yScale.setOnSeekBarChangeListener(scaleListener { hold, rate ->
            config = config.copy(y = config.y.copy(holdDegrees = hold, rateDegrees = rate))
            refreshScaleLabels()
        })
    }

    private fun bindAxis(deadzone: SeekBar, scale: SeekBar, axis: GyroAxis) {
        deadzone.max = 50
        deadzone.progress = (axis.deadzone * 100f).toInt().coerceIn(0, 50)
        showScale(scale, axis)
    }

    private fun showScale(scale: SeekBar, axis: GyroAxis) {
        if (config.mode == "rate") {
            scale.max = 340
            scale.progress = (axis.rateDegrees - 20f).toInt().coerceIn(0, 340)
        } else {
            scale.max = 85
            scale.progress = (axis.holdDegrees - 5f).toInt().coerceIn(0, 85)
        }
    }

    private fun refreshScaleLabels() {
        xDeadzoneLabel.text = deadzoneText(config.x.deadzone)
        yDeadzoneLabel.text = deadzoneText(config.y.deadzone)
        xScaleLabel.text = scaleText(config.x)
        yScaleLabel.text = scaleText(config.y)
    }

    private fun deadzoneText(fraction: Float): String {
        val name = context.gyroString("gyro_deadzone")
        return "$name ${(fraction * 100f).toInt()}%"
    }

    private fun scaleText(axis: GyroAxis): String {
        return if (config.mode == "rate") {
            "${context.gyroString("gyro_rate_scale")} ${axis.rateDegrees.toInt()}"
        } else {
            "${context.gyroString("gyro_hold_scale")} ${axis.holdDegrees.toInt()}"
        }
    }

    private fun deadzoneListener(apply: (Float) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
            if (!fromUser || binding) return
            apply(progress / 100f)
        }

        override fun onStartTrackingTouch(seekBar: SeekBar?) {}

        override fun onStopTrackingTouch(seekBar: SeekBar?) {
            if (binding) return
            callbacks.onChanged(config)
        }
    }

    private fun scaleListener(apply: (Float, Float) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
            if (!fromUser || binding || seekBar == null) return
            val hold = if (config.mode == "rate") {
                if (seekBar === xScale) config.x.holdDegrees else config.y.holdDegrees
            } else {
                progress + 5f
            }
            val rate = if (config.mode == "rate") progress + 20f else {
                if (seekBar === xScale) config.x.rateDegrees else config.y.rateDegrees
            }
            apply(hold, rate)
        }

        override fun onStartTrackingTouch(seekBar: SeekBar?) {}

        override fun onStopTrackingTouch(seekBar: SeekBar?) {
            if (binding) return
            callbacks.onChanged(config)
        }
    }

    private fun selected(onIndex: (Int) -> Unit) = object : android.widget.AdapterView.OnItemSelectedListener {
        override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
            if (binding) return
            onIndex(position)
        }

        override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
    }

    private fun title(text: String): TextView {
        return TextView(context).apply {
            this.text = text
            setTextColor(attrColor(android.R.attr.textColorPrimary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        }
    }

    private fun label(text: String): TextView {
        return TextView(context).apply {
            this.text = text
            setTextColor(attrColor(android.R.attr.textColorSecondary))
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
            setTextColor(attrColor(android.R.attr.textColorPrimary))
            setOnCheckedChangeListener { _, value ->
                if (!binding) onChecked(value)
            }
        }
    }

    private fun spinner(labels: List<String>): Spinner {
        return Spinner(context).apply {
            adapter = object : ArrayAdapter<String>(context, android.R.layout.simple_spinner_item, labels) {
                override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup): View {
                    return colorize(super.getView(position, convertView, parent))
                }

                override fun getDropDownView(position: Int, convertView: View?, parent: android.view.ViewGroup): View {
                    return colorize(super.getDropDownView(position, convertView, parent))
                }

                private fun colorize(view: View): View {
                    (view as? TextView)?.setTextColor(attrColor(android.R.attr.textColorPrimary))
                    return view
                }
            }
        }
    }

    private fun seekBar(): SeekBar {
        return SeekBar(context).apply {
            max = 50
        }
    }

    private fun select(spinner: Spinner, values: List<String>, value: String) {
        val index = values.indexOf(value).coerceAtLeast(0)
        spinner.setSelection(index)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun attrColor(attr: Int): Int {
        val typed = TypedValue()
        return if (context.theme.resolveAttribute(attr, typed, true) && typed.resourceId != 0) {
            context.getColor(typed.resourceId)
        } else {
            typed.data
        }
    }

    companion object {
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

private fun Context.gyroString(name: String): String {
    val id = resources.getIdentifier(name, "string", packageName)
    return if (id != 0) getString(id) else name
}
