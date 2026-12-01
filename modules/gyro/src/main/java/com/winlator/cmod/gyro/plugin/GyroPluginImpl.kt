package com.winlator.cmod.gyro.plugin

import android.app.Activity
import android.content.Context
import android.view.View
import android.view.ViewGroup
import com.winlator.cmod.gyro.GyroProfileCard
import com.winlator.cmod.gyro.GyroRuntime
import com.winlator.cmod.gyro.api.GyroPlugin
import com.winlator.cmod.gyro.api.GyroSessionHost

class GyroPluginImpl : GyroPlugin {
    private var runtime: GyroRuntime? = null

    override fun attach(context: Context) {
        runtime(context)
    }

    override fun noteUnloaded() {
        runtime?.endSession()
        runtime = null
    }

    override fun onProfileDeleted(profileId: Int) {
        runtime?.deleteProfile(profileId)
    }

    override fun bindProfileCard(container: ViewGroup, profileId: Int) {
        val session = runtime(container.context)
        if (container.tag == profileId && container.childCount > 0) return
        container.removeAllViews()
        container.tag = profileId
        if (profileId <= 0) {
            container.visibility = View.GONE
            return
        }
        container.visibility = View.VISIBLE
        val initial = session.load(profileId)
        container.addView(GyroProfileCard.create(container.context, initial, object : GyroProfileCard.Callbacks {
            override fun onChanged(config: com.winlator.cmod.gyro.GyroConfig) {
                session.save(profileId, config)
            }

            override fun onRecalibrate(rotation: Int, accept: (com.winlator.cmod.gyro.GyroNeutral) -> Unit) {
                session.calibrate(profileId, rotation, accept)
            }
        }))
    }

    override fun bindSession(activity: Activity, profileId: Int, host: GyroSessionHost) {
        runtime(activity).bindSession(profileId, host)
    }

    override fun onProfileChanged(profileId: Int) {
        runtime?.onProfileChanged(profileId)
    }

    override fun endSession() {
        runtime?.endSession()
    }

    override fun bindSidebar(button: View) {
        runtime(button.context).bindSidebar(button)
    }

    private fun runtime(context: Context): GyroRuntime {
        val existing = runtime
        if (existing != null) return existing
        return GyroRuntime(context).also { runtime = it }
    }
}
