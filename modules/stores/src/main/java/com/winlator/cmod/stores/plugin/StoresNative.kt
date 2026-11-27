package com.winlator.cmod.stores.plugin

import android.content.Context
import android.util.Log
import java.io.File

/** Loads libludashisteam.so from the installed module directory. */
object StoresNative {
    private const val TAG = "TuningModules"
    @Volatile private var appContext: Context? = null
    @Volatile private var loaded = false

    fun attach(context: Context) {
        appContext = context.applicationContext
    }

    @Synchronized
    fun ensureLoaded(): Boolean {
        if (loaded) return true
        val ctx = appContext ?: return false
        val packaged = File(StoresAssets.moduleDir(ctx), "lib/arm64-v8a/libludashisteam.so")
        if (!packaged.isFile) return false
        // A path can only be System.load()ed once per process and the file must outlive uninstall, so map a unique copy.
        val dir = File(ctx.codeCacheDir, "stores-native/${System.nanoTime()}").apply { mkdirs() }
        val copy = File(dir, "libludashisteam.so")
        return try {
            packaged.copyTo(copy, overwrite = true)
            System.load(copy.absolutePath)
            loaded = true
            true
        } catch (e: Throwable) {
            Log.w(TAG, "Stores native library not available: ${e.message}")
            false
        }
    }
}
