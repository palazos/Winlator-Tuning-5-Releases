package com.winlator.cmod.stores.plugin

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import com.winlator.cmod.container.Container
import com.winlator.cmod.container.Shortcut
import com.winlator.cmod.core.EnvVars
import com.winlator.cmod.gog.GogActivityUi
import com.winlator.cmod.gog.GogDownloadServiceHost
import com.winlator.cmod.gog.GogLibrary
import com.winlator.cmod.gog.GogLoginActivityUi
import com.winlator.cmod.gog.GogSettingsActivityUi
import com.winlator.cmod.steam.SteamActivityUi
import com.winlator.cmod.steam.SteamAchievements
import com.winlator.cmod.steam.SteamCloud
import com.winlator.cmod.steam.SteamFriendsActivityUi
import com.winlator.cmod.steam.SteamFriendsScreen
import com.winlator.cmod.steam.SteamGameDetailFragmentUi
import com.winlator.cmod.steam.SteamGames
import com.winlator.cmod.steam.SteamGoldberg
import com.winlator.cmod.steam.SteamLaunch
import com.winlator.cmod.steam.SteamLibrary
import com.winlator.cmod.steam.SteamNativeCloud
import com.winlator.cmod.steam.SteamServiceHost
import com.winlator.cmod.steam.SteamSession
import com.winlator.cmod.steam.SteamSocial
import com.winlator.cmod.steam.SteamStorage
import com.winlator.cmod.steam.StoreSettingsActivityUi
import com.winlator.cmod.steam.StoresActivity
import com.winlator.cmod.steam.StoresActivityUi
import com.winlator.cmod.stores.LudashiStore
import com.winlator.cmod.stores.StoreActivityUi
import com.winlator.cmod.stores.StoreDetailActivityUi
import com.winlator.cmod.stores.StoreDetailFragmentUi
import com.winlator.cmod.stores.StoreDownloadServiceHost
import com.winlator.cmod.stores.StoreInstalls
import com.winlator.cmod.stores.StoreLoginActivityUi
import com.winlator.cmod.stores.StoreSessions
import com.winlator.cmod.stores.StoreSettingsScreenUi
import com.winlator.cmod.stores.api.StoreStorageNode
import com.winlator.cmod.stores.api.StoresActivityHost
import com.winlator.cmod.stores.api.StoresContract
import com.winlator.cmod.stores.api.StoresDetailHooks
import com.winlator.cmod.stores.api.StoresFragmentHost
import com.winlator.cmod.stores.api.StoresPlugin
import com.winlator.cmod.stores.api.StoresServiceHost
import com.winlator.cmod.ui.library.LibraryCallbacks
import com.winlator.cmod.ui.library.LibraryItem
import java.io.File

/** Dex entry point declared in StoresContract.PLUGIN_CLASS. */
class StoresPluginImpl : StoresPlugin {
    override fun attach(context: Context) {
        StoresNative.attach(context)
    }

    override fun noteUnloaded() {
        // A mapped .so cannot leave the process; reinstall gets a new ClassLoader and a fresh copy.
    }

    override fun ensureNativeLoaded(): Boolean = StoresNative.ensureLoaded()

    override fun isBusy(): Boolean =
        SteamSession.gameActive || SteamSession.downloading || SteamNativeCloud.busy ||
            GogLibrary.state.value.busy || StoreSessions.state(LudashiStore.ITCH).value.busy

    override fun pauseForGame() = StoreSessions.pauseForGame()
    override fun resumeForLibrary() = StoreSessions.resumeForLibrary()

    override fun canLaunch(context: Context, shortcut: Any?): Boolean =
        SteamLaunch.canLaunch(context, shortcut as Shortcut?)

    override fun applyLaunch(context: Context, shortcut: Any?, envVars: Any) =
        SteamLaunch.apply(context, shortcut as Shortcut?, envVars as EnvVars)

    override fun awaitCloudShutdown(context: Context, shortcut: Any?) =
        SteamCloud.awaitShutdown(context, shortcut as Shortcut?)

    override fun launcherArguments(shortcut: Any): String = SteamLaunch.launcherArguments(shortcut as Shortcut)
    override fun gameArguments(shortcut: Any): String = SteamLaunch.gameArguments(shortcut as Shortcut)

    override fun endGameSession(context: Context, steamGame: Boolean) {
        if (steamGame) {
            SteamSocial.closeGuest()
            SteamAchievements.stop()
        }
        SteamSession.endGame(context)
    }

    override fun shutdownSteamService(context: Context) = SteamServiceHost.shutdown(context)
    override fun ensureGoldberg(context: Context) = SteamGoldberg.ensureInstalled(context.applicationContext)

    override fun launchTitle(context: Context, shortcutPath: String?, title: String): String =
        SteamGames.launchTitle(context, shortcutPath, title)

    override fun openHub(context: Context) {
        val intent = Intent(context, StoresActivity::class.java)
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    override fun showSteamMenu(activity: Activity) = SteamLibrary.showMenu(activity)
    override fun openSteamUri(context: Context, uri: String) = SteamLibrary.open(context, uri)

    override fun isPublishedShortcut(context: Context, shortcut: Any): Boolean =
        StoreInstalls.isPublishedShortcut(context, shortcut as Shortcut)

    override fun steamDisplayName(shortcut: Any): String = SteamGames.displayName(shortcut as Shortcut)
    override fun steamGamesChanged() = SteamGames.changed()
    override fun steamGameDirectory(context: Context, appId: Int): File? = runCatching { SteamGames.directory(context, appId) }.getOrNull()
    override fun steamRoot(context: Context): File = SteamStorage.root(context)

    override fun steamSocialEnabled(context: Context): Boolean = SteamSocial.enabled(context)

    @Composable
    override fun FriendsPanel() = SteamFriendsScreen()

    @Suppress("UNCHECKED_CAST")
    @Composable
    override fun LibraryShell(
        localItems: List<Any>,
        showUninstalled: Boolean,
        hostCallbacks: Any,
        body: @Composable (merged: List<Any>, callbacks: Any, steamFilterAvailable: Boolean) -> Unit,
    ) {
        StoresLibraryShell(localItems as List<LibraryItem>, showUninstalled, hostCallbacks as LibraryCallbacks) { merged, callbacks, steamFilter ->
            body(merged, callbacks, steamFilter)
        }
    }

    override fun detailHooks(): StoresDetailHooks = StoresDetailHooksImpl

    override fun storageBusy(): Boolean = isBusy()

    override fun storageNodes(context: Context, containers: List<Any>): List<StoreStorageNode> =
        StoresStorage.nodes(context, containers.filterIsInstance<Container>())

    override fun removeStorageEntry(context: Context, source: String, id: String, fileName: String): Boolean =
        StoresStorage.remove(context, source, id, fileName)

    override fun activityHost(kind: String): StoresActivityHost? = when (kind) {
        StoresContract.KIND_STORES -> StoresActivityUi()
        StoresContract.KIND_STEAM -> SteamActivityUi()
        StoresContract.KIND_STEAM_FRIENDS -> SteamFriendsActivityUi()
        StoresContract.KIND_STEAM_SETTINGS -> StoreSettingsActivityUi()
        StoresContract.KIND_STORE -> StoreActivityUi()
        StoresContract.KIND_STORE_SETTINGS -> StoreSettingsScreenUi()
        StoresContract.KIND_STORE_LOGIN -> StoreLoginActivityUi()
        StoresContract.KIND_STORE_DETAIL -> StoreDetailActivityUi()
        StoresContract.KIND_GOG -> GogActivityUi()
        StoresContract.KIND_GOG_SETTINGS -> GogSettingsActivityUi()
        StoresContract.KIND_GOG_LOGIN -> GogLoginActivityUi()
        else -> null
    }

    override fun fragmentHost(kind: String): StoresFragmentHost? = when (kind) {
        StoresContract.FRAGMENT_STEAM_DETAIL -> SteamGameDetailFragmentUi()
        StoresContract.FRAGMENT_STORE_DETAIL -> StoreDetailFragmentUi()
        else -> null
    }

    override fun serviceHost(kind: String): StoresServiceHost? = when (kind) {
        StoresContract.SERVICE_STEAM -> SteamServiceHost()
        StoresContract.SERVICE_GOG -> GogDownloadServiceHost()
        StoresContract.SERVICE_STORE -> StoreDownloadServiceHost()
        else -> null
    }
}
