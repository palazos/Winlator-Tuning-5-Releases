package com.winlator.cmod.controllerimproves.plugin

import android.app.Activity
import android.content.Context
import android.os.Vibrator
import android.os.VibratorManager
import com.winlator.cmod.controllerimproves.ControllerSidebar
import com.winlator.cmod.controllerimproves.GamepadRumble
import com.winlator.cmod.controllerimproves.VibrationDialog
import com.winlator.cmod.controllerimproves.api.ControllerImprovesPlugin
import com.winlator.cmod.controllerimproves.api.ControllerSidebarHost
import com.winlator.cmod.controllerimproves.api.VibrationWindowHost

class ControllerImprovesPluginImpl : ControllerImprovesPlugin {
    private var haptics = false
    private var timeout = false

    override fun attach(context: Context) {
        GamepadRumble.loadStrength(context.applicationContext)
    }

    override fun noteUnloaded() {
        haptics = false
        timeout = false
        GamepadRumble.reset()
    }

    override fun hapticsEnabled(): Boolean = haptics

    override fun setHapticsEnabled(enabled: Boolean) {
        haptics = enabled
    }

    override fun vibrateDynamicStick(): Boolean = false

    override fun playGameRumble(
        strongMotor: Vibrator?,
        weakMotor: Vibrator?,
        strong: Int,
        weak: Int,
        durationMs: Int
    ): Boolean = GamepadRumble.play(-1, null, -1, -1, strongMotor, weakMotor, strong, weak, durationMs)

    override fun playGameRumble(
        slot: Int,
        manager: VibratorManager?,
        strongId: Int,
        weakId: Int,
        strongMotor: Vibrator?,
        weakMotor: Vibrator?,
        strong: Int,
        weak: Int,
        durationMs: Int
    ): Boolean = GamepadRumble.play(
        slot, manager, strongId, weakId, strongMotor, weakMotor, strong, weak, durationMs
    )

    override fun timeoutEnabled(): Boolean = timeout

    override fun setTimeoutEnabled(enabled: Boolean) {
        timeout = enabled
    }

    override fun bindSidebar(activity: Activity, host: ControllerSidebarHost) {
        ControllerSidebar.bind(activity, host, this)
    }

    override fun openVibration(activity: Activity, host: VibrationWindowHost) {
        VibrationDialog.show(activity, host)
    }
}
