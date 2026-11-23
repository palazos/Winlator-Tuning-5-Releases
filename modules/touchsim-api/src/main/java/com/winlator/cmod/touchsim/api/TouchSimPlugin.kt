package com.winlator.cmod.touchsim.api

import android.app.Activity
import android.content.Context
import android.view.MotionEvent
import android.widget.Switch

/** Persistence callbacks for shortcut extras (host owns gameExtraPut). */
interface TouchSimPersistence {
    fun onTouchEnabled(enabled: Boolean)
    fun onAutoClick(enabled: Boolean)
    fun onAutoButton(right: Boolean)
    fun onScrollInverted(inverted: Boolean)
    fun onScrollSensitivity(level: Int)
}

/** Contract between the product shell and a Dex-loaded TouchSim implementation. */
interface TouchSimPlugin {
    fun attach(context: Context)
    fun noteUnloaded()

    /**
     * Absolute touch gestures. [xServer] is the host XServer instance.
     * [mapToGuest] returns guest pointer coords as int[2].
     */
    fun handleTouch(
        event: MotionEvent,
        xServer: Any,
        mapToGuest: (Float, Float) -> IntArray
    ): Boolean

    fun attachSidebar(
        activity: Activity,
        relativeSwitch: Switch?,
        initialTouch: Boolean,
        initialAuto: Boolean,
        initialButtonRight: Boolean,
        initialScrollInverted: Boolean,
        initialScrollSensitivity: Int,
        persistence: TouchSimPersistence?
    )

    fun onRelativeMouseChanged(checked: Boolean)

    fun setWin32Buttons(enabled: Boolean)
}

object TouchSimContract {
    const val PLUGIN_CLASS = "com.winlator.cmod.touchsim.plugin.TouchSimPluginImpl"
}
