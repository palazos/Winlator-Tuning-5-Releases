package com.winlator.cmod.modules.ui

import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.winlator.cmod.R
import com.winlator.cmod.modules.CatalogEntry
import com.winlator.cmod.modules.ModuleCatalog
import com.winlator.cmod.modules.ModuleDependencies
import com.winlator.cmod.modules.ModuleInstallResult
import com.winlator.cmod.modules.ModuleInstaller
import com.winlator.cmod.modules.ModuleRegistry
import com.winlator.cmod.modules.ModuleReleaseMeta
import com.winlator.cmod.modules.ModuleStore
import com.winlator.cmod.modules.ModuleTaxonomy
import com.winlator.cmod.modules.ModuleUpdateWatch
import com.winlator.cmod.modules.ModuleVersions
import com.winlator.cmod.modules.ModuleIds
import com.winlator.cmod.modules.authorLabel
import com.winlator.cmod.modules.categoryLabel
import com.winlator.cmod.modules.runtime.DirectAudioBridge
import com.winlator.cmod.modules.runtime.GyroBridge
import com.winlator.cmod.modules.runtime.SteamPatchesBridge
import com.winlator.cmod.modules.runtime.StoresBridge
import com.winlator.cmod.modules.runtime.TouchSimBridge
import com.winlator.cmod.modules.runtime.ControllerImprovesBridge
import com.winlator.cmod.modules.runtime.VpnBridge
import com.winlator.cmod.ui.theme.WinZTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal object TuningModulesDialog {
    fun show(activity: ComponentActivity) {
        ModuleRegistry.refresh(activity)
        val dialog = ComponentDialog(activity, R.style.ContentDialog_Dark)
        val composeView = ComposeView(activity).apply {
            setBackgroundColor(AndroidColor.TRANSPARENT)
            setContent {
                WinZTheme { TuningModulesScreen(onClose = dialog::dismiss) }
            }
        }
        dialog.setContentView(composeView)
        dialog.setOnDismissListener { activity.invalidateOptionsMenu() }
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(AndroidColor.TRANSPARENT))
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            attributes = attributes.apply { dimAmount = 0.76f }
        }
        dialog.setOnShowListener {
            dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        dialog.show()
    }
}

@Composable
private fun TuningModulesScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val installed by ModuleRegistry.installedIds.collectAsState()
    val scope = rememberCoroutineScope()
    var busyId by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf("") }
    var catalog by remember { mutableStateOf<List<CatalogEntry>>(emptyList()) }
    var catalogLoading by remember { mutableStateOf(true) }
    var catalogFailed by remember { mutableStateOf(false) }
    var retryTick by remember { mutableIntStateOf(0) }
    var releaseSizes by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }
    var remoteVersions by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var authorFilter by remember { mutableStateOf<String?>(null) }
    var categoryFilter by remember { mutableStateOf<String?>(null) }
    var sizesReady by remember { mutableStateOf(false) }

    LaunchedEffect(retryTick) {
        catalogLoading = true
        catalogFailed = false
        sizesReady = false
        releaseSizes = emptyMap()
        remoteVersions = emptyMap()
        val loaded = withContext(Dispatchers.IO) { ModuleCatalog.load() }
        catalog = loaded
        catalogLoading = false
        if (loaded.isEmpty()) {
            catalogFailed = true
            return@LaunchedEffect
        }
        val metas = withContext(Dispatchers.IO) {
            loaded.mapNotNull { entry -> ModuleReleaseMeta.fetch(entry)?.let { entry.moduleId to it } }
        }
        releaseSizes = metas.mapNotNull { (id, info) ->
            if (info.assetBytes >= 0) id to info.assetBytes else null
        }.toMap()
        remoteVersions = metas.mapNotNull { (id, info) -> info.tagName?.let { id to it } }.toMap()
        sizesReady = true
        withContext(Dispatchers.IO) { ModuleUpdateWatch.refresh(context) }
    }

    val launchInstall: (String, Boolean) -> Unit = { moduleId, replace ->
        error = ""
        busyId = moduleId
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                ModuleInstaller.install(context, moduleId, replace)
            }
            busyId = null
            when (result) {
                is ModuleInstallResult.Ok -> {
                    error = ""
                    when (moduleId) {
                        ModuleIds.VPN -> {
                            VpnBridge.attach(context)
                            VpnBridge.ensureNativeLoaded()
                        }
                        ModuleIds.TOUCHSIM -> TouchSimBridge.attach(context)
                        ModuleIds.CONTROLLER_IMPROVES -> ControllerImprovesBridge.attach(context)
                        ModuleIds.STORES -> StoresBridge.attach(context)
                        ModuleIds.STEAMPATCHES -> SteamPatchesBridge.attach(context)
                        ModuleIds.DIRECTAUDIO -> DirectAudioBridge.attach(context)
                        ModuleIds.GYRO -> GyroBridge.attach(context)
                    }
                    withContext(Dispatchers.IO) { ModuleUpdateWatch.refresh(context) }
                    (context as? ComponentActivity)?.invalidateOptionsMenu()
                }
                is ModuleInstallResult.Err -> error = result.message
            }
        }
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Surface(
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth(0.94f)
                .padding(vertical = 24.dp),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Column(Modifier.padding(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Extension, null, Modifier.size(26.dp))
                    Spacer(Modifier.size(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Tuning Modules", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Install optional features. Uninstall removes the package from this device.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, contentDescription = "Close") }
                }
                Spacer(Modifier.height(16.dp))
                when {
                    catalogLoading -> {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 32.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
                        }
                    }
                    catalogFailed -> {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                "Could not load the module catalog. Check your connection.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error
                            )
                            OutlinedButton(onClick = { retryTick++ }) {
                                Text("Retry")
                            }
                        }
                    }
                    else -> {
                        val authors = catalog.map { it.authorLabel() }.filter { it.isNotBlank() }.distinct()
                            .sortedWith(compareBy(ModuleTaxonomy::authorRank))
                        val categories = ModuleTaxonomy.sortedCategories(catalog.map { it.categoryLabel() })
                        val visible = catalog.filter { entry ->
                            (authorFilter == null || entry.authorLabel() == authorFilter) &&
                                (categoryFilter == null || entry.categoryLabel() == categoryFilter)
                        }
                        Column(
                            Modifier
                                .weight(1f, fill = false)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterSelect("Origin", authors, authorFilter, Modifier.weight(1f)) {
                                    authorFilter = it
                                }
                                FilterSelect("Type", categories, categoryFilter, Modifier.weight(1f)) {
                                    categoryFilter = it
                                }
                            }
                            if (visible.isEmpty()) {
                                Text(
                                    "No modules match these filters.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            ModuleTaxonomy.sortedCategories(visible.map { it.categoryLabel() }).forEach { category ->
                                val inCategory = visible.filter { it.categoryLabel() == category }
                                if (inCategory.isEmpty()) return@forEach
                                Text(
                                    category,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                inCategory.forEach { entry ->
                                    val isInstalled = installed.contains(entry.moduleId)
                                    val missingRequires = ModuleDependencies.missing(context, entry.moduleId, entry.requires)
                                    val requirementNote = if (!isInstalled && missingRequires.isNotEmpty()) {
                                        "Requires " + missingRequires.joinToString { ModuleDependencies.displayName(context, it) }
                                    } else {
                                        null
                                    }
                                    val installedVersion = ModuleStore.readManifest(context, entry.moduleId)?.version
                                    val remoteVersion = remoteVersions[entry.moduleId]
                                    val onDisk = if (isInstalled) ModuleStore.installedSizeBytes(context, entry.moduleId) else 0L
                                    ModuleCard(
                                        entry = entry,
                                        installed = isInstalled,
                                        version = installedVersion,
                                        remoteVersion = remoteVersion,
                                        updateAvailable = isInstalled && installedVersion != null && remoteVersion != null &&
                                            ModuleVersions.isNewer(remoteVersion, installedVersion),
                                        downloadBytes = releaseSizes[entry.moduleId],
                                        sizesReady = sizesReady,
                                        installedBytes = onDisk.takeIf { it > 0L },
                                        busy = busyId == entry.moduleId,
                                        enabled = busyId == null,
                                        requirementNote = requirementNote,
                                        onInstall = { launchInstall(entry.moduleId, false) },
                                        onUpdate = { launchInstall(entry.moduleId, true) },
                                        onUninstall = {
                                            error = ""
                                            busyId = entry.moduleId
                                            scope.launch {
                                                val result = withContext(Dispatchers.IO) {
                                                    ModuleInstaller.uninstall(context, entry.moduleId)
                                                }
                                                busyId = null
                                                when (result) {
                                                    is ModuleInstallResult.Ok -> {
                                                        error = ""
                                                        when (entry.moduleId) {
                                                            ModuleIds.VPN -> VpnBridge.noteUnloaded()
                                                            ModuleIds.TOUCHSIM -> TouchSimBridge.noteUnloaded()
                                                            ModuleIds.CONTROLLER_IMPROVES -> ControllerImprovesBridge.noteUnloaded()
                                                            ModuleIds.STORES -> StoresBridge.noteUnloaded()
                                                            ModuleIds.STEAMPATCHES -> SteamPatchesBridge.noteUnloaded()
                                                            ModuleIds.DIRECTAUDIO -> DirectAudioBridge.noteUnloaded()
                                                            ModuleIds.GYRO -> GyroBridge.noteUnloaded()
                                                        }
                                                        withContext(Dispatchers.IO) { ModuleUpdateWatch.refresh(context) }
                                                        (context as? ComponentActivity)?.invalidateOptionsMenu()
                                                    }
                                                    is ModuleInstallResult.Err -> error = result.message
                                                }
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
                if (error.isNotBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = onClose, modifier = Modifier.align(Alignment.End)) {
                    Text("Done")
                }
            }
        }
    }
}

@Composable
private fun FilterSelect(
    label: String,
    options: List<String>,
    selected: String?,
    modifier: Modifier = Modifier,
    onSelect: (String?) -> Unit,
) {
    if (options.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        Surface(
            onClick = { open = true },
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Row(
                Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        label,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        selected ?: "All",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                Icon(Icons.Filled.ArrowDropDown, null, Modifier.size(20.dp))
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text("All") },
                leadingIcon = {
                    if (selected == null) Icon(Icons.Outlined.Check, null, Modifier.size(18.dp))
                    else Spacer(Modifier.size(18.dp))
                },
                onClick = {
                    onSelect(null)
                    open = false
                },
            )
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option) },
                    leadingIcon = {
                        if (selected == option) Icon(Icons.Outlined.Check, null, Modifier.size(18.dp))
                        else Spacer(Modifier.size(18.dp))
                    },
                    onClick = {
                        onSelect(option)
                        open = false
                    },
                )
            }
        }
    }
}

@Composable
private fun ModuleInfoTip(entry: CatalogEntry, installed: Boolean) {
    var open by remember { mutableStateOf(false) }
    val games = if (open && installed && entry.moduleId == ModuleIds.STEAMPATCHES) {
        SteamPatchesBridge.patchedGames()
    } else {
        emptyList()
    }
    Box {
        IconButton(onClick = { open = !open }, modifier = Modifier.size(36.dp)) {
            Icon(Icons.Outlined.Info, contentDescription = "About ${entry.displayName}", modifier = Modifier.size(20.dp))
        }
        if (open) {
            Popup(
                alignment = Alignment.TopEnd,
                onDismissRequest = { open = false },
                properties = PopupProperties(focusable = true),
            ) {
                Surface(
                    modifier = Modifier
                        .padding(top = 36.dp)
                        .widthIn(max = 280.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    shadowElevation = 6.dp,
                ) {
                    Column(
                        Modifier
                            .heightIn(max = 240.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(entry.description, style = MaterialTheme.typography.bodySmall)
                        ModuleReadmeLink(entry.githubRepo)
                        if (games.isNotEmpty()) {
                            Text(
                                "Patched games",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            games.forEach { game ->
                                Text(game.title, style = MaterialTheme.typography.labelMedium)
                                Text(
                                    game.summary,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModuleCard(
    entry: CatalogEntry,
    installed: Boolean,
    version: String?,
    remoteVersion: String?,
    updateAvailable: Boolean,
    downloadBytes: Long?,
    sizesReady: Boolean,
    installedBytes: Long?,
    busy: Boolean,
    enabled: Boolean,
    requirementNote: String? = null,
    onInstall: () -> Unit,
    onUpdate: () -> Unit,
    onUninstall: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(entry.displayName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        if (updateAvailable) {
                            Spacer(Modifier.size(6.dp))
                            ModuleUpdateMark()
                        }
                    }
                    val author = entry.authorLabel()
                    if (author.isNotBlank()) {
                        Text(author, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(
                        when {
                            updateAvailable -> "Installed ${version.orEmpty()} · ${remoteVersion.orEmpty()} available"
                            installed -> "Installed${version?.let { " · $it" } ?: ""}"
                            else -> "Not installed"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                ModuleInfoTip(entry, installed)
                if (busy) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                }
            }
            if (requirementNote != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    requirementNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                sizeLine(installed, downloadBytes, installedBytes, sizesReady),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (installed && updateAvailable) {
                    OutlinedButton(onClick = onUpdate, enabled = enabled && !busy) {
                        Icon(Icons.Outlined.Download, null, Modifier.size(18.dp))
                        Spacer(Modifier.size(8.dp))
                        Text("Update")
                    }
                }
                if (installed) {
                    OutlinedButton(onClick = onUninstall, enabled = enabled && !busy) {
                        Text("Uninstall")
                    }
                } else {
                    OutlinedButton(onClick = onInstall, enabled = enabled && !busy && requirementNote == null) {
                        Icon(Icons.Outlined.Download, null, Modifier.size(18.dp))
                        Spacer(Modifier.size(8.dp))
                        Text(
                            if (downloadBytes != null) {
                                "Install · ${ModuleReleaseMeta.formatBytes(downloadBytes)}"
                            } else {
                                "Install"
                            }
                        )
                    }
                }
            }
        }
    }
}

private fun sizeLine(
    installed: Boolean,
    downloadBytes: Long?,
    installedBytes: Long?,
    sizesReady: Boolean
): String {
    val parts = mutableListOf<String>()
    if (downloadBytes != null) {
        parts += "Download ${ModuleReleaseMeta.formatBytes(downloadBytes)}"
    }
    if (installed && installedBytes != null) {
        parts += "On device ${ModuleReleaseMeta.formatBytes(installedBytes)}"
    }
    return if (parts.isEmpty()) {
        when {
            !sizesReady && !installed -> "Checking download size…"
            else -> "Size unavailable"
        }
    } else {
        parts.joinToString(" · ")
    }
}
