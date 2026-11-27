package com.winlator.cmod.modules.runtime

import android.content.Context
import android.util.Log
import com.winlator.cmod.modules.ModuleIds
import com.winlator.cmod.modules.ModuleStore
import com.winlator.cmod.steampatches.api.PatchedGame
import com.winlator.cmod.steampatches.api.SteamPatchesContract
import com.winlator.cmod.steampatches.api.SteamPatchesPlugin
import java.io.File

/** Product-side access to the Dex-loaded Steam game patches. */
object SteamPatchesBridge {
    private const val TAG = "TuningModules"

    @Volatile private var plugin: SteamPatchesPlugin? = null
    @Volatile private var appContext: Context? = null

    @JvmStatic
    fun attach(context: Context) {
        appContext = context.applicationContext
        plugin(appContext)
    }

    @JvmStatic
    fun summary(appId: Int): String? = plugin()?.summary(appId)

    @JvmStatic
    fun patchedGames(): List<PatchedGame> {
        val loaded = plugin() ?: return emptyList()
        return try {
            loaded.patchedGames()
        } catch (error: Throwable) {
            Log.w(TAG, "Steam patches list unavailable: ${error.message}")
            emptyList()
        }
    }

    @JvmStatic
    fun apply(gameDir: File, appId: Int) {
        plugin()?.apply(gameDir, appId)
    }

    @JvmStatic
    fun restore(gameDir: File, appId: Int) {
        plugin()?.restore(gameDir, appId)
    }

    @JvmStatic
    fun noteUnloaded() {
        plugin = null
        val ctx = appContext
        if (ctx != null) ModuleDexLoader.drop(ctx, ModuleIds.STEAMPATCHES)
    }

    private fun plugin(context: Context? = null): SteamPatchesPlugin? {
        plugin?.let { return it }
        val ctx = (context ?: appContext)?.applicationContext ?: return null
        if (!ModuleStore.isInstalled(ctx, ModuleIds.STORES)) return null
        if (!ModuleStore.isInstalled(ctx, ModuleIds.STEAMPATCHES)) return null
        val clazz = ModuleDexLoader.loadClass(ctx, ModuleIds.STEAMPATCHES, SteamPatchesContract.PLUGIN_CLASS)
            ?: return null
        return try {
            val instance = clazz.getDeclaredConstructor().newInstance() as SteamPatchesPlugin
            plugin = instance
            instance
        } catch (e: Exception) {
            Log.w(TAG, "Steam patches plugin init failed: ${e.message}")
            null
        }
    }
}
