package com.winlator.cmod.controllerimproves

import android.app.Activity
import android.view.View
import android.widget.Spinner
import android.widget.Switch
import com.winlator.cmod.controllerimproves.api.ControllerProfileInfo
import com.winlator.cmod.controllerimproves.api.ControllerSidebarHost
import com.winlator.cmod.controllerimproves.plugin.ControllerImprovesPluginImpl

/**
 * Per-game controls card. The profile editor opened from the settings button is the host's.
 */
internal object ControllerSidebar {
    fun bind(activity: Activity, host: ControllerSidebarHost, plugin: ControllerImprovesPluginImpl) {
        val spinner = find(activity, "SPInputControlsProfile") as? Spinner
        if (spinner == null) {
            host.finishRestoring()
            return
        }

        val savedProfileId = host.extra("controlsProfile")
        if (host.currentProfileId() < 0 && !savedProfileId.isNullOrEmpty()) {
            val id = savedProfileId.toIntOrNull()
            if (id != null && id > 0) host.showProfile(id)
        }

        val show = flag(host, "showTouchscreenControls", "show_touchscreen_controls_enabled", true)
        host.setShowTouchscreenControls(show)

        val timeout = flag(host, "touchscreenTimeout", "touchscreen_timeout_enabled", false)
        plugin.setTimeoutEnabled(timeout)

        val haptics = flag(host, "touchscreenHaptics", "touchscreen_haptics_enabled", false)
        plugin.setHapticsEnabled(haptics)

        var opacity = host.prefFloat("overlay_opacity", host.defaultOverlayOpacity())
        val savedOpacity = host.extra("controlsOpacity")
        if (savedOpacity != null) {
            opacity = savedOpacity.toFloatOrNull() ?: opacity
        }
        host.setOverlayOpacity(opacity)

        val showSwitch = find(activity, "SWShowTouchscreenControls") as? Switch
        val timeoutSwitch = find(activity, "SWEnableTouchscreenTimeout") as? Switch
        val hapticsSwitch = find(activity, "SWEnableTouchscreenHaptics") as? Switch
        showSwitch?.isChecked = show
        timeoutSwitch?.isChecked = timeout
        hapticsSwitch?.isChecked = haptics

        host.wireOpacity(opacity) { value, isFinal ->
            host.setOverlayOpacity(value)
            host.invalidateControls()
            if (isFinal) host.putExtra("controlsOpacity", value.toString())
        }

        fun profiles(): List<ControllerProfileInfo> = host.profiles(false)

        fun selectedIndex(list: List<ControllerProfileInfo>): Int {
            val current = host.currentProfileId()
            val index = list.indexOfFirst { it.id == current }
            return if (index >= 0) index + 1 else 0
        }

        fun apply() {
            val showNow = showSwitch?.isChecked ?: true
            host.setShowTouchscreenControls(showNow)
            val timeoutNow = timeoutSwitch?.isChecked == true
            val hapticsNow = hapticsSwitch?.isChecked == true
            plugin.setTimeoutEnabled(timeoutNow)
            plugin.setHapticsEnabled(hapticsNow)

            val position = spinner.selectedItemPosition
            val list = profiles()
            val profileId = if (position > 0 && position - 1 < list.size) {
                val profile = list[position - 1]
                host.showProfile(profile.id)
                profile.id.toString()
            } else {
                host.hideProfile()
                null
            }
            // hideProfile turns the show flag back on. The switch is what the user chose.
            host.setShowTouchscreenControls(showNow)

            if (!host.isRestoring()) {
                host.putExtra("showTouchscreenControls", if (showNow) "1" else "0")
                host.putExtra("touchscreenTimeout", if (timeoutNow) "1" else "0")
                host.putExtra("touchscreenHaptics", if (hapticsNow) "1" else "0")
                host.putExtra("controlsProfile", profileId)
            }
            host.applyTimeout(timeoutNow)
        }

        fun loadSpinner() {
            val list = host.profiles(true)
            host.styleProfileSpinner(list.map { it.name }, selectedIndex(list), Runnable { apply() })
        }

        loadSpinner()

        showSwitch?.setOnCheckedChangeListener { _, _ -> apply() }
        timeoutSwitch?.setOnCheckedChangeListener { _, _ -> apply() }
        hapticsSwitch?.setOnCheckedChangeListener { _, _ -> apply() }

        val settings = find(activity, "BTInputControlsSettings")
        settings?.setOnClickListener {
            val position = spinner.selectedItemPosition
            val list = profiles()
            val id = if (position > 0 && position - 1 < list.size) list[position - 1].id else 0
            host.openEditor(id, Runnable {
                host.hideProfile()
                loadSpinner()
                apply()
            })
        }

        apply()
        host.finishRestoring()
    }

    private fun flag(
        host: ControllerSidebarHost,
        extraKey: String,
        prefKey: String,
        defaultValue: Boolean
    ): Boolean {
        val saved = host.extra(extraKey)
        return if (saved == null) host.prefBoolean(prefKey, defaultValue) else saved == "1"
    }

    private fun find(activity: Activity, name: String): View? {
        val id = activity.resources.getIdentifier(name, "id", activity.packageName)
        if (id == 0) return null
        return activity.findViewById(id)
    }
}
