package com.winlator.cmod.controllerimproves.api

import android.app.Activity
import android.content.Context
import android.os.Vibrator
import android.os.VibratorManager

/** One on-screen profile the sidebar can select. Id 0 is not used for "off". */
data class ControllerProfileInfo(val id: Int, val name: String)

fun interface ControllerOpacityListener {
    fun onOpacity(opacity: Float, isFinal: Boolean)
}

/** Slots that currently have a controller. The shell still owns enable and disable. */
interface VibrationWindowHost {
    fun connectedSlots(): IntArray
    fun isVibrationEnabled(slot: Int): Boolean
    fun setVibrationEnabled(slot: Int, enabled: Boolean)
}

/**
 * Host callbacks for the in-game controls card. The editor itself stays in the APK.
 */
interface ControllerSidebarHost {
    fun extra(key: String): String?
    fun putExtra(key: String, value: String?)
    fun prefBoolean(key: String, defaultValue: Boolean): Boolean
    fun prefFloat(key: String, defaultValue: Float): Float
    fun defaultOverlayOpacity(): Float
    fun profiles(reload: Boolean): List<ControllerProfileInfo>
    fun currentProfileId(): Int
    fun showProfile(id: Int)
    fun hideProfile()
    fun setShowTouchscreenControls(show: Boolean)
    fun isShowTouchscreenControls(): Boolean
    fun setOverlayOpacity(opacity: Float)
    fun invalidateControls()
    fun controlsAreVisible(): Boolean
    fun applyTimeout(enabled: Boolean)
    fun openEditor(profileId: Int, onReturn: Runnable)
    fun isRestoring(): Boolean
    fun styleProfileSpinner(profileNames: List<String>, selectedIndex: Int, onSelected: Runnable)
    fun wireOpacity(initialOpacity: Float, listener: ControllerOpacityListener)
    fun finishRestoring()
}

/** Contract between the product shell and the Dex-loaded controller improves plugin. */
interface ControllerImprovesPlugin {
    fun attach(context: Context)
    fun noteUnloaded()

    /** Sidebar switch, stored per game by this module. */
    fun hapticsEnabled(): Boolean
    fun setHapticsEnabled(enabled: Boolean)

    /** Dynamic Stick covers a large invisible area, so this module does not buzz it. */
    fun vibrateDynamicStick(): Boolean

    /**
     * Rumble for an external gamepad. Return true if this build handled it.
     * Older module builds do not have this method; the shell keeps its one-shot.
     */
    fun playGameRumble(
        strongMotor: Vibrator?,
        weakMotor: Vibrator?,
        strong: Int,
        weak: Int,
        durationMs: Int
    ): Boolean

    /**
     * Same rumble, with the pad's VibratorManager so both motors are one effect.
     * [strongId] and [weakId] are -1 when that motor is absent.
     * A module from before this method throws; the shell then tries [playGameRumble].
     */
    fun playGameRumble(
        slot: Int,
        manager: VibratorManager?,
        strongId: Int,
        weakId: Int,
        strongMotor: Vibrator?,
        weakMotor: Vibrator?,
        strong: Int,
        weak: Int,
        durationMs: Int
    ): Boolean

    fun timeoutEnabled(): Boolean
    fun setTimeoutEnabled(enabled: Boolean)

    fun bindSidebar(activity: Activity, host: ControllerSidebarHost)

    /**
     * Replaces the shell's vibration list while this module is installed.
     * A module from before this method throws, and the shell keeps its dialog.
     */
    fun openVibration(activity: Activity, host: VibrationWindowHost)
}

object ControllerImprovesContract {
    const val PLUGIN_CLASS = "com.winlator.cmod.controllerimproves.plugin.ControllerImprovesPluginImpl"
}
