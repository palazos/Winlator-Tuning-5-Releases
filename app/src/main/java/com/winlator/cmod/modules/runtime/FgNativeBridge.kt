package com.winlator.cmod.modules.runtime

import android.content.Context
import android.util.Log
import com.winlator.cmod.modules.ModuleIds
import com.winlator.cmod.modules.ModuleStore
import java.io.File

/** Loads Frame Gen native plugins from installed Tuning Modules. */
object FgNativeBridge {
    private const val TAG = "TuningModules"

    @Volatile private var loaded = false

    init {
        try {
            System.loadLibrary("fg_loader")
        } catch (t: Throwable) {
            Log.w(TAG, "fg_loader not available yet: ${t.message}")
        }
    }

    @JvmStatic
    fun reload(context: Context) {
        val app = context.applicationContext
        nativeUnloadAll()
        loaded = false
        var any = false
        for (id in ModuleIds.FRAME_GEN_IDS) {
            if (!ModuleStore.isInstalled(app, id)) continue
            val libDir = File(ModuleStore.moduleDir(app, id), "lib/arm64-v8a")
            if (!libDir.isDirectory) continue
            if (nativeLoadModule(id, libDir.absolutePath)) {
                any = true
                Log.i(TAG, "Loaded FG module $id")
            } else {
                Log.w(TAG, "Failed to load FG module $id from ${libDir.absolutePath}")
            }
        }
        loaded = any
    }

    @JvmStatic
    fun unload() {
        nativeUnloadAll()
        loaded = false
    }

    @JvmStatic
    fun isLoaded(): Boolean = loaded

    @JvmStatic
    external fun nativeLoadModule(moduleId: String, libDir: String): Boolean

    @JvmStatic
    external fun nativeUnloadAll()

    @JvmStatic
    external fun nativeHasEngine(moduleId: String): Boolean
}
