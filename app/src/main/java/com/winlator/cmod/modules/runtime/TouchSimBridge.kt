package com.winlator.cmod.modules.runtime

import android.app.Activity
import android.content.Context
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.widget.Switch
import com.winlator.cmod.modules.ModuleIds
import com.winlator.cmod.modules.ModuleStore
import com.winlator.cmod.touchsim.api.TouchSimContract
import com.winlator.cmod.touchsim.api.TouchSimPersistence
import com.winlator.cmod.touchsim.api.TouchSimPlugin

/** Product-side access to the Dex-loaded TouchSim plugin. */
object TouchSimBridge {
    private const val TAG = "TuningModules"

    @Volatile private var plugin: TouchSimPlugin? = null
    @Volatile private var appContext: Context? = null

    @JvmStatic
    fun attach(context: Context) {
        appContext = context.applicationContext
        plugin()?.attach(context)
    }

    @JvmStatic
    fun isAvailable(context: Context? = null): Boolean {
        val ctx = (context ?: appContext)?.applicationContext ?: return false
        if (!ModuleStore.isInstalled(ctx, ModuleIds.TOUCHSIM)) return false
        return plugin(ctx) != null
    }

    @JvmStatic
    fun handleTouch(
        context: Context,
        event: MotionEvent,
        xServer: Any?,
        mapToGuest: (Float, Float) -> IntArray
    ): Boolean {
        if (xServer == null) return false
        val loaded = plugin(context) ?: return false
        return loaded.handleTouch(event, xServer, mapToGuest)
    }

    @JvmStatic
    fun attachSidebar(
        activity: Activity,
        relativeSwitch: Switch?,
        initialTouch: Boolean,
        initialAuto: Boolean,
        initialButtonRight: Boolean,
        initialScrollInverted: Boolean,
        initialScrollSensitivity: Int,
        persistence: TouchSimPersistence?
    ) {
        appContext = activity.applicationContext
        val card = activity.findViewById<View>(
            activity.resources.getIdentifier("LLTouchSim", "id", activity.packageName)
        )
        val loaded = plugin(activity)
        if (loaded == null) {
            card?.visibility = View.GONE
            return
        }
        loaded.attachSidebar(
            activity,
            relativeSwitch,
            initialTouch,
            initialAuto,
            initialButtonRight,
            initialScrollInverted,
            initialScrollSensitivity,
            persistence
        )
    }

    @JvmStatic
    fun onRelativeMouseChanged(checked: Boolean) {
        plugin()?.onRelativeMouseChanged(checked)
    }

    @JvmStatic
    fun setWin32Buttons(enabled: Boolean) {
        plugin()?.setWin32Buttons(enabled)
    }

    @JvmStatic
    fun noteUnloaded() {
        plugin?.noteUnloaded()
        plugin = null
        val ctx = appContext
        if (ctx != null) ModuleDexLoader.drop(ctx, ModuleIds.TOUCHSIM)
    }

    private fun plugin(context: Context? = null): TouchSimPlugin? {
        plugin?.let { return it }
        val ctx = (context ?: appContext)?.applicationContext ?: return null
        if (!ModuleStore.isInstalled(ctx, ModuleIds.TOUCHSIM)) return null
        val clazz = ModuleDexLoader.loadClass(ctx, ModuleIds.TOUCHSIM, TouchSimContract.PLUGIN_CLASS)
            ?: return null
        return try {
            val instance = clazz.getDeclaredConstructor().newInstance() as TouchSimPlugin
            instance.attach(ctx)
            plugin = instance
            instance
        } catch (e: Exception) {
            Log.w(TAG, "TouchSim plugin init failed: ${e.message}")
            null
        }
    }
}
