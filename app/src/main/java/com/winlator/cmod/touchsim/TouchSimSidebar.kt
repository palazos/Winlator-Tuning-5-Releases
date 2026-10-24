package com.winlator.cmod.touchsim

import android.app.Activity
import android.view.View
import android.widget.Switch
import com.winlator.cmod.R

object TouchSimSidebar {
    private var updating = false
    private var restoreRelative = false
    private var touchSwitch: Switch? = null
    private var autoSwitch: Switch? = null

    @JvmStatic
    fun attach(activity: Activity, relativeSwitch: Switch?) {
        val touch = activity.findViewById<Switch>(R.id.SWTouchSim)
        val auto = activity.findViewById<Switch>(R.id.SWTouchSimAutoclick)
        touchSwitch = touch
        autoSwitch = auto
        if (!TouchSimFeature.ENABLED || touch == null || auto == null) {
            touch?.visibility = View.GONE
            auto?.visibility = View.GONE
            return
        }

        TouchSimSession.setActive(false)
        TouchSimSession.setAutoClick(true)
        touch.isChecked = false
        auto.isChecked = false
        auto.isEnabled = false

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
                updating = true
                auto.isEnabled = true
                auto.isChecked = true
                updating = false
                TouchSimSession.setAutoClick(true)
                TouchSimSession.setActive(true)
            } else {
                TouchSimSession.setActive(false)
                updating = true
                auto.isChecked = false
                auto.isEnabled = false
                updating = false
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
        }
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
        TouchSimSession.setActive(false)
    }
}
