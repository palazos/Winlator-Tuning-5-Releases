package com.winlator.cmod.touchsim.plugin

import android.app.Activity
import android.content.Context
import android.view.MotionEvent
import android.widget.Switch
import com.winlator.cmod.touchsim.TouchSimFeature
import com.winlator.cmod.touchsim.TouchSimSession
import com.winlator.cmod.touchsim.TouchSimSidebar
import com.winlator.cmod.touchsim.api.TouchSimPersistence
import com.winlator.cmod.touchsim.api.TouchSimPlugin
import com.winlator.cmod.xserver.XServer

class TouchSimPluginImpl : TouchSimPlugin {
    override fun attach(context: Context) {
        TouchSimFeature.ENABLED = true
    }

    override fun noteUnloaded() {
        TouchSimSession.setActive(false)
        TouchSimFeature.ENABLED = false
    }

    override fun handleTouch(
        event: MotionEvent,
        xServer: Any,
        mapToGuest: (Float, Float) -> IntArray
    ): Boolean {
        val server = xServer as? XServer ?: return false
        return TouchSimSession.handle(event, server) { x, y -> mapToGuest(x, y) }
    }

    override fun attachSidebar(
        activity: Activity,
        relativeSwitch: Switch?,
        initialTouch: Boolean,
        initialAuto: Boolean,
        initialButtonRight: Boolean,
        initialScrollInverted: Boolean,
        initialScrollSensitivity: Int,
        persistence: TouchSimPersistence?
    ) {
        TouchSimSidebar.attach(
            activity,
            relativeSwitch,
            initialTouch,
            initialAuto,
            initialButtonRight,
            initialScrollInverted,
            initialScrollSensitivity,
            persistence?.let { p ->
                object : TouchSimSidebar.Persistence {
                    override fun onTouchEnabled(enabled: Boolean) = p.onTouchEnabled(enabled)
                    override fun onAutoClick(enabled: Boolean) = p.onAutoClick(enabled)
                    override fun onAutoButton(right: Boolean) = p.onAutoButton(right)
                    override fun onScrollInverted(inverted: Boolean) = p.onScrollInverted(inverted)
                    override fun onScrollSensitivity(level: Int) = p.onScrollSensitivity(level)
                }
            }
        )
    }

    override fun onRelativeMouseChanged(checked: Boolean) {
        TouchSimSidebar.onRelativeMouseChanged(checked)
    }

    override fun setWin32Buttons(enabled: Boolean) {
        TouchSimSession.setWin32Buttons(enabled)
    }
}
