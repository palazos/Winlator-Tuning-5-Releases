package com.winlator.cmod.touchsim

import android.app.Activity
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import com.winlator.cmod.R

object TouchSimSidebar {
    interface Persistence {
        fun onTouchEnabled(enabled: Boolean)
        fun onAutoClick(enabled: Boolean)
        fun onAutoButton(right: Boolean)
    }

    private var updating = false
    private var restoreRelative = false
    private var touchSwitch: Switch? = null
    private var autoSwitch: Switch? = null
    private var buttonRow: View? = null
    private var buttonLabel: TextView? = null
    private var buttonSpinner: Spinner? = null
    private var persistence: Persistence? = null

    @JvmStatic
    fun attach(
        activity: Activity,
        relativeSwitch: Switch?,
        initialTouch: Boolean,
        initialAuto: Boolean,
        initialButtonRight: Boolean,
        persistence: Persistence?
    ) {
        val card = activity.findViewById<View>(R.id.LLTouchSim)
        val touch = activity.findViewById<Switch>(R.id.SWTouchSim)
        val auto = activity.findViewById<Switch>(R.id.SWTouchSimAutoclick)
        val row = activity.findViewById<View>(R.id.LLTouchSimButton)
        val label = activity.findViewById<TextView>(R.id.TVTouchSimButton)
        val spinner = activity.findViewById<Spinner>(R.id.SPTouchSimButton)
        touchSwitch = touch
        autoSwitch = auto
        buttonRow = row
        buttonLabel = label
        buttonSpinner = spinner
        this.persistence = persistence
        if (!TouchSimFeature.ENABLED || touch == null || auto == null) {
            card?.visibility = View.GONE
            return
        }

        // Remember autoclick even while the mode is off, so the next enable restores it.
        TouchSimSession.setAutoClick(initialAuto)
        TouchSimSession.setAutoButtonRight(initialButtonRight)
        TouchSimSession.setActive(initialTouch)
        touch.isChecked = initialTouch
        auto.isEnabled = initialTouch
        auto.isChecked = initialTouch && initialAuto
        if (spinner != null) {
            val adapter = object : ArrayAdapter<String>(
                activity, android.R.layout.simple_spinner_item, arrayOf("Left", "Right")
            ) {
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val view = super.getView(position, convertView, parent) as TextView
                    view.setTextColor(Color.parseColor("#EEF7FF"))
                    view.textSize = 14f
                    view.isSingleLine = true
                    return view
                }

                override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val view = super.getDropDownView(position, convertView, parent) as TextView
                    view.setTextColor(Color.parseColor("#EEF7FF"))
                    view.setBackgroundColor(Color.parseColor("#0E2231"))
                    view.textSize = 14f
                    return view
                }
            }
            adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            updating = true
            spinner.adapter = adapter
            spinner.setSelection(if (initialButtonRight) 1 else 0, false)
            spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    if (updating) return
                    val right = position == 1
                    TouchSimSession.setAutoButtonRight(right)
                    persistence?.onAutoButton(right)
                }

                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
            spinner.post { updating = false }
        }
        syncButtonRow()

        touch.setOnCheckedChangeListener { _, checked ->
            if (updating) return@setOnCheckedChangeListener
            if (checked) {
                // Relative mode sends clicks through WinHandler at (0, 0), so the
                // absolute pointer would not land on the touch.
                restoreRelative = relativeSwitch?.isChecked == true
                if (restoreRelative && relativeSwitch != null) {
                    updating = true
                    relativeSwitch.isChecked = false
                    updating = false
                }
                val keepAuto = TouchSimSession.isAutoClick()
                updating = true
                auto.isEnabled = true
                auto.isChecked = keepAuto
                updating = false
                TouchSimSession.setAutoClick(keepAuto)
                TouchSimSession.setActive(true)
                syncButtonRow()
                persistence?.onTouchEnabled(true)
            } else {
                TouchSimSession.setActive(false)
                updating = true
                auto.isChecked = false
                auto.isEnabled = false
                updating = false
                syncButtonRow()
                persistence?.onTouchEnabled(false)
                if (restoreRelative && relativeSwitch != null) {
                    restoreRelative = false
                    updating = true
                    relativeSwitch.isChecked = true
                    updating = false
                }
            }
        }

        auto.setOnCheckedChangeListener { _, checked ->
            if (updating) return@setOnCheckedChangeListener
            TouchSimSession.setAutoClick(checked)
            syncButtonRow()
            persistence?.onAutoClick(checked)
        }
    }

    private fun syncButtonRow() {
        val enabled = touchSwitch?.isChecked == true && autoSwitch?.isChecked == true
        buttonSpinner?.isEnabled = enabled
        buttonLabel?.isEnabled = enabled
        buttonRow?.alpha = if (enabled) 1f else 0.45f
    }

    @JvmStatic
    fun onRelativeMouseChanged(checked: Boolean) {
        if (!TouchSimFeature.ENABLED || updating || !checked || !TouchSimSession.isActive()) return
        restoreRelative = false
        updating = true
        touchSwitch?.isChecked = false
        autoSwitch?.isChecked = false
        autoSwitch?.isEnabled = false
        updating = false
        syncButtonRow()
        TouchSimSession.setActive(false)
        persistence?.onTouchEnabled(false)
    }
}
