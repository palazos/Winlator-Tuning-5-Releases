package com.winlator.cmod.ui.library

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.material3.AlertDialog
import android.content.Intent
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import com.winlator.cmod.MainActivity
import com.winlator.cmod.R
import com.winlator.cmod.modules.runtime.StoresBridge
import com.winlator.cmod.ui.LibraryToolbarActions
import com.winlator.cmod.ui.applyAppFullscreen
import com.winlator.cmod.ui.theme.WinZTheme
import com.winlator.cmod.ui.uiStr
import java.util.concurrent.atomic.AtomicInteger

@Immutable
data class LibraryItem @JvmOverloads constructor(
    val id: String,
    val shortcutPath: String,
    val name: String,
    val containerName: String,
    val coverPath: String?,
    val bannerPath: String?,
    val iconPath: String?,
    val fallbackIcon: Bitmap?,
    val favorite: Boolean,
    val lastRunAt: Long,
    val wineVersion: String? = null,
    val renderer: String? = null,
    val steamAppId: Int? = null
)

@Stable
interface LibraryCallbacks {
    fun onOpen(shortcutPath: String)
    fun onRun(shortcutPath: String)
    fun onGridViewChanged(gridView: Boolean)
    fun onAction(shortcutPath: String, action: String)
    fun onArtworkNeeded(shortcutPath: String, kind: String)
    fun onScanGames()
    fun onRemoveAllShortcuts()
}

class LibraryComposeController internal constructor(
    private val context: Context,
    private val items: MutableState<List<LibraryItem>>,
    private val grid: MutableState<Boolean>,
    private val query: MutableState<String>,
    private val selectedShortcutPath: MutableState<String?>,
    private val showAddGames: MutableState<Boolean>
) {
    private val statePreferences = context.getSharedPreferences("library_compose_state", Context.MODE_PRIVATE)
    private val metadataGeneration = AtomicInteger(0)
    private val mainHandler = Handler(Looper.getMainLooper())
    companion object { private val metadataWorker = java.util.concurrent.Executors.newSingleThreadExecutor() }

    fun setItems(value: List<LibraryItem>) {
        val snapshot = value.toList()
        items.value = snapshot
        val generation = metadataGeneration.incrementAndGet()
        metadataWorker.execute {
            if (metadataGeneration.get() != generation) return@execute
            val resolved = resolveLibraryEnvironmentLabels(context, snapshot)
            mainHandler.post {
                if (metadataGeneration.get() == generation) items.value = resolved
            }
        }
    }

    fun dispose() { metadataGeneration.incrementAndGet() }

    fun showAddGamesChooser() { showAddGames.value = true }
    fun setGridView(value: Boolean) { grid.value = value }
    fun setSearchQuery(value: String?) { query.value = value?.trim().orEmpty() }

    fun setSelectedShortcutPath(value: String?) {
        selectedShortcutPath.value = value
        statePreferences.edit().apply {
            if (value.isNullOrEmpty()) remove("selected_shortcut_path")
            else putString("selected_shortcut_path", value)
        }.apply()
    }
}

class LibraryComposeBinding internal constructor(
    val view: ComposeView,
    val controller: LibraryComposeController
)

object LibraryComposeHost {
    const val ACTION_SETTINGS = "settings"
    const val ACTION_ICON = "icon"
    const val ACTION_CLONE = "clone"
    const val ACTION_HOME = "home"
    const val ACTION_EXPORT = "export"
    const val ACTION_REMOVE = "remove"
    const val ACTION_FAVORITE = "favorite"

    @JvmStatic
    fun create(
        context: Context,
        initialGridView: Boolean,
        callbacks: LibraryCallbacks
    ): LibraryComposeBinding {
        val activity = context as? MainActivity
        applyAppFullscreen(activity)
        activity?.let(LibraryToolbarActions::install)

        val items = mutableStateOf<List<LibraryItem>>(emptyList())
        val grid = mutableStateOf(initialGridView)
        val query = mutableStateOf("")
        val showAddGames = mutableStateOf(false)
        val selectedShortcutPath = mutableStateOf(
            context.getSharedPreferences("library_compose_state", Context.MODE_PRIVATE)
                .getString("selected_shortcut_path", null)
        )
        val controller = LibraryComposeController(
            context.applicationContext,
            items,
            grid,
            query,
            selectedShortcutPath,
            showAddGames
        )
        val view = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                WinZTheme {
                    val libraryPrefs = remember { context.getSharedPreferences("library_compose_state", 0) }
                    val showUninstalled = remember { mutableStateOf(libraryPrefs.getBoolean("show-uninstalled", false)) }
                    CompositionLocalProvider(LocalArtworkMotion provides rememberArtworkMotionEnabled(), LocalShowUninstalled provides showUninstalled) {
                        val storesAvailable = StoresBridge.rememberAvailable(context)
                        val shell = if (storesAvailable) StoresBridge.libraryShell(context) else null
                        if (shell != null) {
                            @Suppress("UNCHECKED_CAST")
                            shell.LibraryShell(items.value, showUninstalled.value, callbacks) { merged, combined, steamFilterAvailable ->
                                LibraryRootWithoutEmptyDescription(merged as List<LibraryItem>, grid.value, query.value, selectedShortcutPath, combined as LibraryCallbacks, showAddGames, steamFilterAvailable) { query.value = it }
                            }
                        } else {
                            LibraryRootWithoutEmptyDescription(items.value, grid.value, query.value, selectedShortcutPath, callbacks, showAddGames, false) { query.value = it }
                        }
                    }
                }
            }
        }
        return LibraryComposeBinding(view, controller)
    }
}

internal enum class LibraryFilter { All, Favorites, Recent, Steam }

internal fun steamLibraryFilterAvailable(enabled: Boolean, signedIn: Boolean, savedAccount: Boolean): Boolean =
    enabled && (signedIn || savedAccount)

internal fun filterLibraryItems(items: List<LibraryItem>, filter: LibraryFilter): List<LibraryItem> {
    return when (filter) {
        LibraryFilter.All -> items.sortedByDescending(::isInstalledLibraryItem)
        LibraryFilter.Favorites -> items.filter { it.favorite }
        LibraryFilter.Recent -> items.sortedByDescending { it.lastRunAt }
        LibraryFilter.Steam -> items.filter { it.shortcutPath.startsWith("steam://") && it.shortcutPath.removePrefix("steam://").toIntOrNull() != null }
    }
}

internal fun filterLibraryStores(items: List<LibraryItem>, mask: Int): List<LibraryItem> = items.filter {
    val bit = if (it.shortcutPath.startsWith("steam://")) 2 else if (it.shortcutPath.startsWith("gog://")) 4 else if (it.shortcutPath.startsWith("itch://")) 8 else 1
    mask and bit != 0
}

internal fun isInstalledLibraryItem(item: LibraryItem): Boolean {
    val remote = item.shortcutPath.startsWith("steam://") || item.shortcutPath.startsWith("gog://") || item.shortcutPath.startsWith("itch://")
    return !remote || item.containerName.endsWith("· Installed")
}
