package com.winlator.cmod.modules.runtime

import android.app.Activity
import android.content.Context
import android.util.Log
import android.view.View
import android.view.ViewGroup
import com.winlator.cmod.R
import com.winlator.cmod.gyro.api.GyroContract
import com.winlator.cmod.gyro.api.GyroPlugin
import com.winlator.cmod.gyro.api.GyroSessionHost
import com.winlator.cmod.modules.ModuleIds
import com.winlator.cmod.modules.ModuleStore
import java.io.File

/** Product-side access to Gyroscope Controls. Absent plugin leaves sticks and the mouse alone. */
object GyroBridge {
    private const val TAG = "TuningModules"

    @Volatile private var plugin: GyroPlugin? = null
    @Volatile private var appContext: Context? = null

    @JvmStatic
    fun attach(context: Context) {
        appContext = context.applicationContext
        plugin()?.attach(context)
    }

    @JvmStatic
    fun bindProfileCard(container: ViewGroup, profileId: Int) {
        val loaded = plugin(container.context)
        if (loaded == null) {
            container.removeAllViews()
            container.tag = null
            container.visibility = View.GONE
            return
        }
        loaded.bindProfileCard(container, profileId)
    }

    @JvmStatic
    fun bindSession(activity: Activity, profileId: Int, host: GyroSessionHost) {
        appContext = activity.applicationContext
        plugin(activity)?.bindSession(activity, profileId, host)
    }

    @JvmStatic
    fun onProfileChanged(profileId: Int) {
        plugin()?.onProfileChanged(profileId)
    }

    @JvmStatic
    fun endSession() {
        plugin?.endSession()
    }

    @JvmStatic
    fun bindSidebar(activity: Activity) {
        val button = activity.findViewById<View>(R.id.BTGyroRecalibrate) ?: return
        val loaded = plugin(activity)
        if (loaded == null) {
            button.visibility = View.GONE
            return
        }
        loaded.bindSidebar(button)
    }

    @JvmStatic
    fun onProfileDeleted(context: Context, profileId: Int) {
        val loaded = plugin(context)
        if (loaded != null) {
            loaded.onProfileDeleted(profileId)
            return
        }
        File(File(context.applicationContext.filesDir, "gyro"), "$profileId.json").delete()
    }

    @JvmStatic
    fun noteUnloaded() {
        plugin?.noteUnloaded()
        plugin = null
        val ctx = appContext
        if (ctx != null) ModuleDexLoader.drop(ctx, ModuleIds.GYRO)
    }

    private fun plugin(context: Context? = null): GyroPlugin? {
        plugin?.let { return it }
        val ctx = (context ?: appContext)?.applicationContext ?: return null
        if (!ModuleStore.isInstalled(ctx, ModuleIds.GYRO)) return null
        val clazz = ModuleDexLoader.loadClass(ctx, ModuleIds.GYRO, GyroContract.PLUGIN_CLASS) ?: return null
        return try {
            val instance = clazz.getDeclaredConstructor().newInstance() as GyroPlugin
            instance.attach(ctx)
            plugin = instance
            instance
        } catch (e: Exception) {
            Log.w(TAG, "Gyro plugin init failed: ${e.message}")
            null
        }
    }
}
