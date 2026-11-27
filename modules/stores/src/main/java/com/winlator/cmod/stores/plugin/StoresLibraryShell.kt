package com.winlator.cmod.stores.plugin

import android.content.Intent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.winlator.cmod.R
import com.winlator.cmod.gog.GogDownloadPanel
import com.winlator.cmod.gog.GogLibrary
import com.winlator.cmod.gog.GogSettings
import com.winlator.cmod.steam.SteamCredentials
import com.winlator.cmod.steam.SteamDownloadPanel
import com.winlator.cmod.steam.SteamLibrary
import com.winlator.cmod.steam.SteamService
import com.winlator.cmod.steam.SteamSettings
import com.winlator.cmod.steam.observeSteam
import com.winlator.cmod.steam.rememberSteamLibrary
import com.winlator.cmod.stores.LudashiStore
import com.winlator.cmod.stores.StoreInstalls
import com.winlator.cmod.stores.StoreSessions
import com.winlator.cmod.stores.StoreTransferPanel
import com.winlator.cmod.stores.storeHash
import com.winlator.cmod.ui.library.LibraryCallbacks
import com.winlator.cmod.ui.library.LibraryComposeHost
import com.winlator.cmod.ui.library.LibraryItem
import com.winlator.cmod.ui.uiStr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Steam + GOG + itch.io merge for the Library, plus their download panels. */
@Composable
internal fun StoresLibraryShell(
    localItems: List<LibraryItem>,
    showUninstalled: Boolean,
    callbacks: LibraryCallbacks,
    body: @Composable (merged: List<LibraryItem>, callbacks: LibraryCallbacks, steamFilterAvailable: Boolean) -> Unit,
) {
    val context = LocalContext.current
    val steam = observeSteam()
    val gog by GogLibrary.state.collectAsStateWithLifecycle()
    val gogEnabled = GogSettings.enabled(context)
    val gogItems by produceState<List<LibraryItem>>(emptyList(), gog.games, gog.installed, gog.revision, gogEnabled, showUninstalled) {
        value = withContext(Dispatchers.IO) { GogLibrary.items(context, gog, mainLibraryOnly = !showUninstalled) }
    }
    val itch by StoreSessions.state(LudashiStore.ITCH).collectAsStateWithLifecycle()
    val itchEnabled = LudashiStore.ITCH.enabled(context)
    val pendingStoreRemoval = remember { mutableStateOf<String?>(null) }
    val removalScope = rememberCoroutineScope()
    val libraryOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(libraryOwner, gogEnabled, itchEnabled) {
        libraryOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            StoreSessions.resumeForLibrary()
            if (gogEnabled) GogLibrary.open(context)
            if (itchEnabled) StoreSessions.open(context, LudashiStore.ITCH)
            awaitCancellation()
        }
    }
    val itchItems by produceState<List<LibraryItem>>(emptyList(), itch.games, itch.installed, itch.revision, itchEnabled, showUninstalled) {
        value = withContext(Dispatchers.IO) { StoreSessions.items(context, LudashiStore.ITCH, itch, mainLibraryOnly = !showUninstalled) }
    }
    val enabled = SteamSettings.enabled(context)
    val steamFilterAvailable = enabled && (steam.signedIn || steam.savedAccount)
    LaunchedEffect(enabled) {
        val saved = withContext(Dispatchers.IO) { enabled && SteamCredentials.load(context) != null }
        if (saved) context.startForegroundService(Intent(context, SteamService::class.java))
    }
    val steamItems = rememberSteamLibrary(context, steam.library, enabled, mainLibraryOnly = !showUninstalled, includeDemos = true)
    val merged = remember(localItems, steamItems, gogItems, gog.installed, gogEnabled, itchItems, itch.installed, itchEnabled) {
        val knownSteam = steamItems.mapNotNull { SteamLibrary.appId(it.shortcutPath) }.toSet()
        val gogShortcuts = if (gogEnabled) gog.installed.values.map { it.optString("shortcut") }.toSet() else emptySet()
        val storeShortcuts = if (itchEnabled) itch.installed.values else emptyList()
        val knownStoreShortcuts = storeShortcuts.map { it.optString("shortcut") }.toSet()
        val local = localItems.filter { it.shortcutPath !in knownStoreShortcuts && (it.steamAppId == null || it.steamAppId !in knownSteam) && it.shortcutPath !in gogShortcuts }
            .map { item ->
                item.steamAppId?.let { id ->
                    item.copy(id = "steam-$id", shortcutPath = "steam://$id", containerName = "Steam · Installed")
                } ?: item
            }.distinctBy { it.id }
        local + steamItems + gogItems + itchItems
    }
    val combined = remember(context, callbacks) { object : LibraryCallbacks {
        override fun onOpen(shortcutPath: String) { if (SteamLibrary.appId(shortcutPath) != null) SteamLibrary.open(context, shortcutPath) else if (GogLibrary.id(shortcutPath) != null) GogLibrary.openGame(context, shortcutPath) else if (LudashiStore.fromPath(shortcutPath) != null) StoreSessions.openGame(context, shortcutPath) else callbacks.onOpen(shortcutPath) }
        override fun onRun(shortcutPath: String) { if (SteamLibrary.appId(shortcutPath) != null) SteamLibrary.open(context, shortcutPath) else if (GogLibrary.id(shortcutPath) != null) GogLibrary.openGame(context, shortcutPath) else if (LudashiStore.fromPath(shortcutPath) != null) StoreSessions.openGame(context, shortcutPath) else callbacks.onRun(shortcutPath) }
        override fun onGridViewChanged(gridView: Boolean) = callbacks.onGridViewChanged(gridView)
        override fun onAction(shortcutPath: String, action: String) {
            val steamId = SteamLibrary.appId(shortcutPath)
            val store = LudashiStore.fromPath(shortcutPath)
            if (steamId != null && action == LibraryComposeHost.ACTION_EXPORT) {
                SteamLibrary.exportShortcut(context, steamId)
            } else if (steamId != null) SteamLibrary.open(context, shortcutPath)
            else if (GogLibrary.id(shortcutPath) != null) GogLibrary.openGame(context, shortcutPath)
            else if (store != null && action == LibraryComposeHost.ACTION_REMOVE) {
                val id = android.net.Uri.decode(shortcutPath.substringAfter("://"))
                if (StoreSessions.state(store).value.installed.containsKey(storeHash(id).take(32))) {
                    pendingStoreRemoval.value = shortcutPath
                } else StoreSessions.removeFromLibrary(context, store, shortcutPath)
            }
            else if (store != null) StoreSessions.openGame(context, shortcutPath)
            else callbacks.onAction(shortcutPath, action)
        }
        override fun onArtworkNeeded(shortcutPath: String, kind: String) { if (SteamLibrary.appId(shortcutPath) != null) SteamLibrary.requestArtwork(context, shortcutPath, kind) else if (GogLibrary.id(shortcutPath) != null) GogLibrary.requestArt(context, shortcutPath) else if (LudashiStore.fromPath(shortcutPath) != null) StoreSessions.requestArt(context, shortcutPath) else callbacks.onArtworkNeeded(shortcutPath, kind) }
        override fun onScanGames() = callbacks.onScanGames()
        override fun onRemoveAllShortcuts() = callbacks.onRemoveAllShortcuts()
    } }
    pendingStoreRemoval.value?.let { path ->
        val store = LudashiStore.ITCH
        val id = android.net.Uri.decode(path.substringAfter("://"))
        val record = itch.installed[storeHash(id).take(32)]
        if (record != null) AlertDialog(
            onDismissRequest = { pendingStoreRemoval.value = null },
            title = { Text(uiStr(R.string.store_remove_library)) },
            text = { Text(uiStr(R.string.itch_remove_installed_help)) },
            dismissButton = { TextButton(onClick = { pendingStoreRemoval.value = null }) { Text(uiStr(R.string.cancel)) } },
            confirmButton = {
                Column {
                    TextButton(onClick = {
                        StoreSessions.removeFromLibrary(context, store, path)
                        pendingStoreRemoval.value = null
                    }) { Text(uiStr(R.string.itch_remove_shortcut_only)) }
                    TextButton(onClick = {
                        pendingStoreRemoval.value = null
                        removalScope.launch {
                            val result = withContext(Dispatchers.IO) { runCatching {
                                StoreInstalls.uninstall(context, record)
                                StoreSessions.removeFromLibrary(context, store, path)
                            } }
                            result.onFailure { android.widget.Toast.makeText(context, it.message.orEmpty(), android.widget.Toast.LENGTH_LONG).show() }
                        }
                    }) { Text(uiStr(R.string.steam_ui_uninstall)) }
                }
            }
        )
    }
    Column(Modifier.fillMaxSize()) {
        val configuration = androidx.compose.ui.platform.LocalConfiguration.current
        if (configuration.screenWidthDp <= configuration.screenHeightDp) {
            SteamDownloadPanel(steam)
            if (gogEnabled && gog.busy) GogDownloadPanel(gog, modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp))
            if (itchEnabled && itch.busy) StoreTransferPanel(LudashiStore.ITCH, itch, Modifier.padding(horizontal = 14.dp, vertical = 8.dp))
        } else {
            LandscapeDownloadStrip(steam, gog.takeIf { gogEnabled }, itch.takeIf { itchEnabled })
        }
        Box(Modifier.weight(1f)) {
            body(merged, combined, steamFilterAvailable)
        }
    }
}
