package com.winlator.cmod.stores.api

import android.app.Activity
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.IBinder
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.Composable
import androidx.fragment.app.Fragment
import java.io.File

/**
 * Contract between the product shell and the Dex-loaded Stores (Steam, itch.io, GOG) module.
 * Host types (Shortcut, LibraryItem, EnvVars, ...) cross the boundary as [Any] because the API
 * module cannot see the application classes.
 */
interface StoresPlugin {
    fun attach(context: Context)
    fun noteUnloaded()
    fun ensureNativeLoaded(): Boolean

    /** True while a Steam game session or a store download is running. */
    fun isBusy(): Boolean

    fun pauseForGame()
    fun resumeForLibrary()

    fun canLaunch(context: Context, shortcut: Any?): Boolean
    fun applyLaunch(context: Context, shortcut: Any?, envVars: Any)
    fun awaitCloudShutdown(context: Context, shortcut: Any?)
    fun launcherArguments(shortcut: Any): String
    fun gameArguments(shortcut: Any): String
    fun endGameSession(context: Context, steamGame: Boolean)
    fun shutdownSteamService(context: Context)
    fun ensureGoldberg(context: Context)
    fun launchTitle(context: Context, shortcutPath: String?, title: String): String

    fun openHub(context: Context)
    fun showSteamMenu(activity: Activity)
    fun openSteamUri(context: Context, uri: String)
    fun isPublishedShortcut(context: Context, shortcut: Any): Boolean

    fun steamDisplayName(shortcut: Any): String
    fun steamGamesChanged()
    fun steamGameDirectory(context: Context, appId: Int): File?
    fun steamRoot(context: Context): File

    fun steamSocialEnabled(context: Context): Boolean
    @Composable fun FriendsPanel()

    /** Merges Steam, GOG and itch.io entries into [localItems] and draws the download panels. */
    @Composable
    fun LibraryShell(
        localItems: List<Any>,
        showUninstalled: Boolean,
        hostCallbacks: Any,
        body: @Composable (merged: List<Any>, callbacks: Any, steamFilterAvailable: Boolean) -> Unit,
    )

    fun detailHooks(): StoresDetailHooks

    fun storageBusy(): Boolean
    fun storageNodes(context: Context, containers: List<Any>): List<StoreStorageNode>
    /** Returns true when [source] belongs to a store and the entry was handled. */
    fun removeStorageEntry(context: Context, source: String, id: String, fileName: String): Boolean

    fun activityHost(kind: String): StoresActivityHost?
    fun fragmentHost(kind: String): StoresFragmentHost?
    fun serviceHost(kind: String): StoresServiceHost?
}

/** Steam details that the shared game-detail screen reads. */
interface StoresDetailHooks {
    val shortcutRevision: Int
    fun steamShortcut(context: Context, appId: Int): Any?
    @Composable fun steamArtwork(appId: Int, kind: String): String?
    @Composable fun userDataRevision(): Int
    fun steamPlayData(context: Context, appId: Int): org.json.JSONObject?
    fun steamMode(context: Context, appId: Int): String
    @Composable fun InfoPanel(appId: Int, landscape: Boolean, onArtwork: Boolean)
    fun exportShortcut(context: Context, appId: Int)
    fun modeStatus(appId: Int): StoreModeProgress?
    fun gameActive(): Boolean
}

data class StoreModeProgress(val stage: String, val done: Long, val total: Long, val busy: Boolean, val error: String)

data class StoreStorageNode(
    val file: File,
    val category: String,
    val title: String,
    val source: String,
    val id: String,
    val removable: Boolean,
    val artwork: String,
)

/** Runs the body of an Activity that the APK declares as a thin stub. */
interface StoresActivityHost {
    fun onCreate(activity: Activity, savedInstanceState: Bundle?)
    fun onResume(activity: Activity) {}
    fun onSaveInstanceState(activity: Activity, outState: Bundle) {}
    /** Returns true when the back press was consumed. */
    fun onBackPressed(activity: Activity): Boolean = false
    fun onDestroy(activity: Activity) {}
}

interface StoresFragmentHost {
    fun onCreateView(fragment: Fragment, inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View?
    fun onResume(fragment: Fragment) {}
}

interface StoresServiceHost {
    fun onCreate(service: Service) {}
    fun onStartCommand(service: Service, intent: Intent?, flags: Int, startId: Int): Int
    fun onTaskRemoved(service: Service, rootIntent: Intent?) {}
    fun onDestroy(service: Service) {}
    fun onBind(intent: Intent?): IBinder? = null
}

object StoresContract {
    const val PLUGIN_CLASS = "com.winlator.cmod.stores.plugin.StoresPluginImpl"

    const val KIND_STORES = "stores"
    const val KIND_STEAM = "steam"
    const val KIND_STEAM_FRIENDS = "steam-friends"
    const val KIND_STEAM_SETTINGS = "steam-settings"
    const val KIND_STORE = "store"
    const val KIND_STORE_SETTINGS = "store-settings"
    const val KIND_STORE_LOGIN = "store-login"
    const val KIND_STORE_DETAIL = "store-detail"
    const val KIND_GOG = "gog"
    const val KIND_GOG_SETTINGS = "gog-settings"
    const val KIND_GOG_LOGIN = "gog-login"

    const val FRAGMENT_STEAM_DETAIL = "steam-detail"
    const val FRAGMENT_STORE_DETAIL = "store-detail"

    const val SERVICE_STEAM = "steam"
    const val SERVICE_GOG = "gog"
    const val SERVICE_STORE = "store"

    const val STEAM_SERVICE = "com.winlator.cmod.steam.SteamService"
    const val GOG_DOWNLOAD_SERVICE = "com.winlator.cmod.gog.GogDownloadService"
    const val STORE_DOWNLOAD_SERVICE = "com.winlator.cmod.stores.StoreDownloadService"
}
