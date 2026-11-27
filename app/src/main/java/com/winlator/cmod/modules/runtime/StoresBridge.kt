package com.winlator.cmod.modules.runtime

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.fragment.app.Fragment
import com.winlator.cmod.R
import com.winlator.cmod.container.Shortcut
import com.winlator.cmod.core.EnvVars
import com.winlator.cmod.modules.ModuleIds
import com.winlator.cmod.modules.ModuleStore
import com.winlator.cmod.stores.api.StoreStorageNode
import com.winlator.cmod.stores.api.StoresActivityHost
import com.winlator.cmod.stores.api.StoresContract
import com.winlator.cmod.stores.api.StoresDetailHooks
import com.winlator.cmod.stores.api.StoresFragmentHost
import com.winlator.cmod.stores.api.StoresPlugin
import com.winlator.cmod.stores.api.StoresServiceHost
import com.winlator.cmod.ui.uiStr
import java.io.File

/** Product-side access to the Dex-loaded Stores (Steam, itch.io, GOG) plugin. Without it every call is a safe no-op. */
object StoresBridge {
    private const val TAG = "TuningModules"

    @Volatile private var plugin: StoresPlugin? = null
    @Volatile private var appContext: Context? = null

    // Compose reads this so screens react when the module is installed or removed.
    private var revision by mutableStateOf(0)

    @JvmStatic
    fun attach(context: Context) {
        appContext = context.applicationContext
        plugin(context)?.attach(context)
        revision++
    }

    @JvmStatic
    fun isAvailable(context: Context? = null): Boolean {
        val ctx = (context ?: appContext)?.applicationContext ?: return false
        if (!ModuleStore.isInstalled(ctx, ModuleIds.STORES)) return false
        return plugin(ctx) != null
    }

    /** Snapshot-aware availability for composables. */
    @Composable
    fun rememberAvailable(context: Context): Boolean {
        revision
        return isAvailable(context)
    }

    @JvmStatic
    fun isBusy(): Boolean = plugin?.isBusy() == true

    @JvmStatic
    fun ensureNativeLoaded(): Boolean = plugin()?.ensureNativeLoaded() == true

    /** Stops the three foreground services, drops the ClassLoader and frees mapped native copies. */
    @JvmStatic
    fun purge(context: Context) {
        val app = context.applicationContext
        plugin?.runCatching { shutdownSteamService(app) }
        listOf(
            StoresContract.STEAM_SERVICE,
            StoresContract.GOG_DOWNLOAD_SERVICE,
            StoresContract.STORE_DOWNLOAD_SERVICE
        ).forEach { name ->
            runCatching { app.stopService(Intent().setComponent(ComponentName(app.packageName, name))) }
        }
        plugin?.noteUnloaded()
        plugin = null
        ModuleDexLoader.drop(app, ModuleIds.STORES)
        purgeWorkDirs(app)
        revision++
    }

    @JvmStatic
    fun noteUnloaded() {
        val ctx = appContext
        if (ctx != null) purge(ctx) else {
            plugin?.noteUnloaded()
            plugin = null
            revision++
        }
    }

    /** Unique native copies live under code_cache; remove them with the module. */
    @JvmStatic
    fun purgeWorkDirs(context: Context) {
        File(context.applicationContext.codeCacheDir, "stores-native").deleteRecursively()
    }

    // --- Lifecycle around a game ---

    @JvmStatic
    fun pauseForGame() { plugin?.pauseForGame() }

    @JvmStatic
    fun resumeForLibrary() { plugin?.resumeForLibrary() }

    /** Steam shortcuts cannot start without the module; other shortcuts are unaffected. */
    @JvmStatic
    fun canLaunch(context: Context, shortcut: Shortcut?): Boolean {
        if (shortcut == null || shortcut.getExtra("steamAppId").isEmpty()) return true
        return plugin(context)?.canLaunch(context, shortcut) == true
    }

    @JvmStatic
    fun applyLaunch(context: Context, shortcut: Shortcut?, env: EnvVars) {
        plugin(context)?.applyLaunch(context, shortcut, env)
    }

    @JvmStatic
    fun awaitCloudShutdown(context: Context, shortcut: Shortcut) {
        plugin(context)?.awaitCloudShutdown(context, shortcut)
    }

    @JvmStatic
    fun launcherArguments(shortcut: Shortcut): String =
        plugin()?.launcherArguments(shortcut) ?: shortcut.getExtra("execArgs")

    @JvmStatic
    fun gameArguments(shortcut: Shortcut): String =
        plugin()?.gameArguments(shortcut) ?: shortcut.getExtra("execArgs")

    @JvmStatic
    fun endGameSession(context: Context, steamGame: Boolean) {
        plugin?.endGameSession(context, steamGame)
    }

    @JvmStatic
    fun shutdownSteamService(context: Context) {
        plugin?.shutdownSteamService(context)
    }

    @JvmStatic
    fun ensureGoldberg(context: Context) {
        plugin(context)?.ensureGoldberg(context)
    }

    @JvmStatic
    fun launchTitle(context: Context, shortcutPath: String?, title: String): String =
        plugin(context)?.launchTitle(context, shortcutPath, title) ?: title

    // --- UI entry points ---

    @JvmStatic
    fun openHub(context: Context) {
        val loaded = plugin(context)
        if (loaded == null) { notInstalled(context); return }
        loaded.openHub(context)
    }

    @JvmStatic
    fun showSteamMenu(activity: Activity) {
        val loaded = plugin(activity)
        if (loaded == null) { notInstalled(activity); return }
        loaded.showSteamMenu(activity)
    }

    @JvmStatic
    fun openSteamUri(context: Context, uri: String) {
        val loaded = plugin(context)
        if (loaded == null) { notInstalled(context); return }
        loaded.openSteamUri(context, uri)
    }

    @JvmStatic
    fun isPublishedShortcut(context: Context, shortcut: Shortcut): Boolean =
        plugin(context)?.isPublishedShortcut(context, shortcut) ?: true

    @JvmStatic
    fun steamDisplayName(shortcut: Shortcut): String =
        plugin()?.steamDisplayName(shortcut) ?: shortcut.name

    @JvmStatic
    fun steamGamesChanged() { plugin?.steamGamesChanged() }

    @JvmStatic
    fun steamGameDirectory(context: Context, appId: Int): File? = plugin(context)?.steamGameDirectory(context, appId)

    @JvmStatic
    fun steamRoot(context: Context): File =
        plugin(context)?.steamRoot(context) ?: File(context.filesDir, "steam-library/common")

    fun steamSocialEnabled(context: Context): Boolean = plugin(context)?.steamSocialEnabled(context) == true

    @Composable
    fun FriendsPanel() { plugin?.FriendsPanel() }

    // --- Library / details ---

    fun libraryShell(context: Context): StoresPlugin? = plugin(context)

    fun detailHooks(): StoresDetailHooks? = plugin?.detailHooks()

    // --- Storage screen ---

    @JvmStatic
    fun storageBusy(): Boolean = plugin?.storageBusy() == true

    fun storageNodes(context: Context, containers: List<Any>): List<StoreStorageNode> =
        plugin(context)?.storageNodes(context, containers).orEmpty()

    @JvmStatic
    fun removeStorageEntry(context: Context, source: String, id: String, fileName: String): Boolean =
        plugin(context)?.removeStorageEntry(context, source, id, fileName) == true

    // --- Stubs declared in the manifest ---

    fun attachActivity(activity: Activity, kind: String, savedInstanceState: Bundle?): StoresActivityHost? {
        val host = plugin(activity)?.activityHost(kind) ?: return null
        host.onCreate(activity, savedInstanceState)
        return host
    }

    fun fragmentHost(fragment: Fragment, kind: String): StoresFragmentHost? = plugin(fragment.requireContext())?.fragmentHost(kind)

    fun serviceHost(kind: String, context: Context): StoresServiceHost? = plugin(context)?.serviceHost(kind)

    private fun notInstalled(context: Context) {
        Toast.makeText(context, uiStr(R.string.stores_module_required), Toast.LENGTH_LONG).show()
    }

    private fun plugin(context: Context? = null): StoresPlugin? {
        plugin?.let { return it }
        val ctx = (context ?: appContext)?.applicationContext ?: return null
        if (!ModuleStore.isInstalled(ctx, ModuleIds.STORES)) return null
        val clazz = ModuleDexLoader.loadClass(ctx, ModuleIds.STORES, StoresContract.PLUGIN_CLASS)
            ?: return null
        return try {
            val instance = clazz.getDeclaredConstructor().newInstance() as StoresPlugin
            instance.attach(ctx)
            plugin = instance
            instance
        } catch (e: Exception) {
            Log.w(TAG, "Stores plugin init failed: ${e.message}")
            null
        }
    }
}
