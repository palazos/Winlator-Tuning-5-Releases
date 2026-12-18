package com.winlator.cmod.modules.runtime

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.View
import com.winlator.cmod.controllerimproves.api.ControllerImprovesContract
import com.winlator.cmod.controllerimproves.api.ControllerImprovesPlugin
import com.winlator.cmod.controllerimproves.api.ControllerSidebarHost
import com.winlator.cmod.controllerimproves.api.VibrationWindowHost
import com.winlator.cmod.modules.ModuleIds
import com.winlator.cmod.modules.ModuleStore
import com.winlator.cmod.winhandler.WinHandler

/** Product-side access to Tuning Controller Improves. Absent plugin keeps Ludashi behavior. */
object ControllerImprovesBridge {
    private const val TAG = "TuningModules"

    @Volatile private var plugin: ControllerImprovesPlugin? = null
    @Volatile private var appContext: Context? = null

    @JvmStatic
    fun attach(context: Context) {
        appContext = context.applicationContext
        plugin()?.attach(context)
    }

    @JvmStatic
    fun isActive(context: Context? = null): Boolean {
        val ctx = (context ?: appContext)?.applicationContext ?: return false
        if (!ModuleStore.isInstalled(ctx, ModuleIds.CONTROLLER_IMPROVES)) return false
        return plugin(ctx) != null
    }

    @JvmStatic
    fun hapticsEnabled(context: Context, preferences: SharedPreferences): Boolean {
        val loaded = plugin(context)
        if (loaded != null) return loaded.hapticsEnabled()
        return preferences.getBoolean("touchscreen_haptics_enabled", true)
    }

    @JvmStatic
    fun setHapticsEnabled(context: Context, enabled: Boolean) {
        plugin(context)?.setHapticsEnabled(enabled)
    }

    /** Ludashi buzzes the Dynamic Stick. The module leaves that touch silent. */
    @JvmStatic
    fun onDynamicStickDown(view: View, hapticsEnabled: Boolean) {
        val loaded = plugin(view.context)
        if (loaded != null) {
            if (loaded.vibrateDynamicStick() && hapticsEnabled) {
                view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            }
            return
        }
        if (hapticsEnabled) view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    /**
     * External gamepad rumble. False means the shell plays its own one-shot
     * (no module, or a module build from before this method).
     */
    @JvmStatic
    fun playGameRumble(
        context: Context,
        strongMotor: Vibrator?,
        weakMotor: Vibrator?,
        strong: Int,
        weak: Int,
        durationMs: Int
    ): Boolean {
        val loaded = plugin(context) ?: return false
        return try {
            loaded.playGameRumble(strongMotor, weakMotor, strong, weak, durationMs)
        } catch (e: AbstractMethodError) {
            false
        } catch (e: NoSuchMethodError) {
            false
        }
    }

    /**
     * Both motors as one effect, keyed by the gamepad slot. A module that only
     * has the vibrator form is used instead, and still keeps the shell one-shot
     * from running when it handles the call.
     */
    @JvmStatic
    fun playGameRumble(
        context: Context,
        slot: Int,
        manager: VibratorManager?,
        strongId: Int,
        weakId: Int,
        strongMotor: Vibrator?,
        weakMotor: Vibrator?,
        strong: Int,
        weak: Int,
        durationMs: Int
    ): Boolean {
        val loaded = plugin(context) ?: return false
        return try {
            loaded.playGameRumble(
                slot, manager, strongId, weakId, strongMotor, weakMotor, strong, weak, durationMs
            )
        } catch (e: AbstractMethodError) {
            playGameRumble(context, strongMotor, weakMotor, strong, weak, durationMs)
        } catch (e: NoSuchMethodError) {
            playGameRumble(context, strongMotor, weakMotor, strong, weak, durationMs)
        }
    }

    /** Null keeps the global preference. A loaded module answers from the sidebar switch. */
    @JvmStatic
    fun timeoutEnabled(context: Context): Boolean? {
        val loaded = plugin(context) ?: return null
        return loaded.timeoutEnabled()
    }

    /**
     * False keeps the shell dialog: no module, or a module from before this window.
     */
    @JvmStatic
    fun openVibration(activity: Activity, host: VibrationWindowHost): Boolean {
        val loaded = plugin(activity) ?: return false
        return try {
            loaded.openVibration(activity, host)
            true
        } catch (e: AbstractMethodError) {
            false
        } catch (e: NoSuchMethodError) {
            false
        }
    }

    @JvmStatic
    fun bindSidebar(activity: Activity, host: ControllerSidebarHost): Boolean {
        appContext = activity.applicationContext
        val loaded = plugin(activity) ?: return false
        loaded.bindSidebar(activity, host)
        return true
    }

    @JvmStatic
    fun onDeviceAdded(context: Context, handler: WinHandler, deviceId: Int) {
        if (plugin(context) == null) return
        handler.assignConnectedDevice(deviceId)
    }

    @JvmStatic
    fun preAssignControllers(context: Context, handler: WinHandler) {
        if (plugin(context) == null) return
        handler.preAssignConnectedControllers()
    }

    @JvmStatic
    fun noteUnloaded() {
        plugin?.noteUnloaded()
        plugin = null
        val ctx = appContext
        if (ctx != null) ModuleDexLoader.drop(ctx, ModuleIds.CONTROLLER_IMPROVES)
    }

    private fun plugin(context: Context? = null): ControllerImprovesPlugin? {
        plugin?.let { return it }
        val ctx = (context ?: appContext)?.applicationContext ?: return null
        if (!ModuleStore.isInstalled(ctx, ModuleIds.CONTROLLER_IMPROVES)) return null
        val clazz = ModuleDexLoader.loadClass(ctx, ModuleIds.CONTROLLER_IMPROVES, ControllerImprovesContract.PLUGIN_CLASS)
            ?: return null
        return try {
            val instance = clazz.getDeclaredConstructor().newInstance() as ControllerImprovesPlugin
            instance.attach(ctx)
            plugin = instance
            instance
        } catch (e: Exception) {
            Log.w(TAG, "Controller improves plugin init failed: ${e.message}")
            null
        }
    }
}
