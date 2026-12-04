package com.winlator.cmod.gyro.api

import android.app.Activity
import android.view.ViewGroup

/** What the game activity lets the gyro module drive. */
interface GyroSessionHost {
    fun displayRotation(): Int

    /** Guest pixels across the landscape screen. The pointer travel follows this. */
    fun pointerSpanX(): Int

    /** Guest pixels down the landscape screen. */
    fun pointerSpanY(): Int
    fun onStick(lx: Float, ly: Float, rx: Float, ry: Float)
    fun onMouse(dx: Int, dy: Int)
    fun clearStick()

    /** Place the pointer in the middle of the screen without a look delta. */
    fun centerPointer()
}

/** Contract between the product shell and the Dex-loaded gyro plugin. */
interface GyroPlugin {
    fun attach(context: android.content.Context)
    fun noteUnloaded()

    fun onProfileDeleted(profileId: Int)

    /** Input Controls card for [profileId]. Zero hides it. */
    fun bindProfileCard(container: ViewGroup, profileId: Int)

    fun bindSession(activity: Activity, profileId: Int, host: GyroSessionHost)
    fun onProfileChanged(profileId: Int)
    fun endSession()

    /** In-game Recalibrate row. The host keeps it gone until this runs. */
    fun bindSidebar(button: android.view.View)
}

object GyroContract {
    const val PLUGIN_CLASS = "com.winlator.cmod.gyro.plugin.GyroPluginImpl"
}
