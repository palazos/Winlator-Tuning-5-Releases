package com.winlator.cmod.controllerimproves.plugin

import android.app.Activity
import android.content.Context
import com.winlator.cmod.controllerimproves.ControllerSidebar
import com.winlator.cmod.controllerimproves.api.ControllerImprovesPlugin
import com.winlator.cmod.controllerimproves.api.ControllerSidebarHost

class ControllerImprovesPluginImpl : ControllerImprovesPlugin {
    private var haptics = false
    private var timeout = false

    override fun attach(context: Context) {}

    override fun noteUnloaded() {
        haptics = false
        timeout = false
    }

    override fun hapticsEnabled(): Boolean = haptics

    override fun setHapticsEnabled(enabled: Boolean) {
        haptics = enabled
    }

    override fun vibrateDynamicStick(): Boolean = false

    override fun timeoutEnabled(): Boolean = timeout

    override fun setTimeoutEnabled(enabled: Boolean) {
        timeout = enabled
    }

    override fun bindSidebar(activity: Activity, host: ControllerSidebarHost) {
        ControllerSidebar.bind(activity, host, this)
    }
}
