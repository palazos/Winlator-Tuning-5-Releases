package com.winlator.cmod.ui.onboarding

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.winlator.cmod.R
import com.winlator.cmod.modules.CatalogEntry
import com.winlator.cmod.modules.FgEngineRegistry
import com.winlator.cmod.modules.ModuleCatalog
import com.winlator.cmod.modules.ModuleDependencies
import com.winlator.cmod.modules.ModuleIds
import com.winlator.cmod.modules.ModuleInstallResult
import com.winlator.cmod.modules.ModuleInstaller
import com.winlator.cmod.modules.ModuleTaxonomy
import com.winlator.cmod.modules.authorLabel
import com.winlator.cmod.modules.categoryLabel
import com.winlator.cmod.modules.runtime.DirectAudioBridge
import com.winlator.cmod.modules.runtime.GyroBridge
import com.winlator.cmod.modules.runtime.SteamPatchesBridge
import com.winlator.cmod.modules.runtime.StoresBridge
import com.winlator.cmod.modules.runtime.TouchSimBridge
import com.winlator.cmod.modules.runtime.ControllerImprovesBridge
import com.winlator.cmod.modules.runtime.VpnBridge
import com.winlator.cmod.modules.ui.ModuleReadmeLink
import com.winlator.cmod.ui.uiStr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun OnboardingModulesScreen(
    onBack: () -> Unit,
    onContinue: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var catalog by remember { mutableStateOf<List<CatalogEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var retryTick by remember { mutableIntStateOf(0) }
    var selectedRaw by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    val selected = remember(selectedRaw) {
        selectedRaw.split('\n').filter { it.isNotBlank() }.toSet()
    }

    LaunchedEffect(retryTick) {
        loading = true
        failed = false
        val loaded = withContext(Dispatchers.IO) { ModuleCatalog.load() }
        catalog = loaded
        loading = false
        failed = loaded.isEmpty()
    }

    fun writeSelection(next: Set<String>) {
        selectedRaw = next.joinToString("\n")
    }

    fun toggle(entry: CatalogEntry) {
        if (busy) return
        val byId = catalog.associateBy { it.moduleId }
        val next = selected.toMutableSet()
        if (entry.moduleId in next) {
            next.remove(entry.moduleId)
            var changed = true
            while (changed) {
                changed = false
                val dropped = next.filter { id ->
                    requiresOf(id, byId[id]).any { it !in next }
                }
                if (dropped.isNotEmpty()) {
                    next.removeAll(dropped.toSet())
                    changed = true
                }
            }
        } else {
            val queue = ArrayDeque<String>()
            queue.add(entry.moduleId)
            while (queue.isNotEmpty()) {
                val id = queue.removeFirst()
                if (!next.add(id)) continue
                requiresOf(id, byId[id]).forEach { required ->
                    if (byId.containsKey(required)) queue.add(required)
                }
            }
        }
        writeSelection(next)
    }

    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                Text(
                    uiStr(R.string.ui_onboarding_modules_title),
                    style = MaterialTheme.typography.headlineLarge,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    uiStr(R.string.ui_onboarding_modules_body),
                    modifier = Modifier.padding(top = 8.dp),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (busy && status.isNotBlank()) {
                    Spacer(Modifier.height(16.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.size(10.dp))
                        Text(status, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                if (error.isNotBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                }
                Spacer(Modifier.height(8.dp))
            }
            when {
                loading -> item {
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 24.dp),
                        horizontalArrangement = Arrangement.Center
                    ) {
                        CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
                    }
                }
                failed -> item {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            uiStr(R.string.ui_onboarding_modules_catalog_failed),
                            color = MaterialTheme.colorScheme.error
                        )
                        OutlinedButton(onClick = { retryTick++ }, enabled = !busy) {
                            Text(uiStr(R.string.ui_onboarding_modules_retry))
                        }
                    }
                }
                else -> {
                    val list = this
                    val grouped = ModuleTaxonomy.sortedCategories(catalog.map { it.categoryLabel() })
                    grouped.forEach { category ->
                        val rows = catalog.filter { it.categoryLabel() == category }
                        if (rows.isEmpty()) return@forEach
                        list.item(key = "cat-$category") {
                            Column {
                                Text(
                                    category,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        list.items(rows, key = { it.moduleId }) { entry ->
                            val required = requiresOf(entry.moduleId, entry)
                                .map { id ->
                                    catalog.find { it.moduleId == id }?.displayName
                                        ?: ModuleDependencies.displayName(context, id)
                                }
                            ModulePickRow(
                                entry = entry,
                                checked = entry.moduleId in selected,
                                enabled = !busy,
                                requirement = if (required.isEmpty()) null else {
                                    uiStr(R.string.ui_onboarding_modules_requires, required.joinToString(", "))
                                },
                                onToggle = { toggle(entry) }
                            )
                        }
                    }
                }
            }
        }
        Surface(
            color = MaterialTheme.colorScheme.background,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .45f))
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onBack,
                    enabled = !busy,
                    modifier = Modifier.weight(1f).height(48.dp),
                    shape = RoundedCornerShape(12.dp)
                ) { Text(uiStr(R.string.ui_back)) }
                OutlinedButton(
                    onClick = onContinue,
                    enabled = !busy && !loading,
                    modifier = Modifier.weight(1f).height(48.dp),
                    shape = RoundedCornerShape(12.dp)
                ) { Text(uiStr(R.string.ui_skip)) }
                Button(
                    onClick = {
                        if (busy || loading) return@Button
                        if (selected.isEmpty()) {
                            onContinue()
                            return@Button
                        }
                        busy = true
                        error = ""
                        scope.launch {
                            val message = installSelected(context, catalog, selected) { status = it }
                            busy = false
                            status = ""
                            if (message == null) onContinue() else error = message
                        }
                    },
                    enabled = !busy && !loading && !failed,
                    modifier = Modifier.weight(1f).height(48.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(
                        if (selected.isEmpty()) uiStr(R.string._continue)
                        else uiStr(R.string.ui_onboarding_modules_install)
                    )
                }
            }
        }
    }
}

@Composable
private fun ModulePickRow(
    entry: CatalogEntry,
    checked: Boolean,
    enabled: Boolean,
    requirement: String?,
    onToggle: () -> Unit
) {
    Surface(
        onClick = onToggle,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = if (checked) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Row(Modifier.padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(entry.displayName, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val author = entry.authorLabel()
                if (author.isNotBlank()) {
                    Text(author, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (requirement != null) {
                    Text(requirement, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (entry.description.isNotBlank()) {
                ModuleDescriptionButton(entry.displayName, entry.description, entry.githubRepo)
            }
            Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        }
    }
}

@Composable
private fun ModuleDescriptionButton(name: String, description: String, githubRepo: String) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = !open }, modifier = Modifier.size(36.dp)) {
            Icon(Icons.Outlined.Info, contentDescription = name, modifier = Modifier.size(20.dp))
        }
        if (open) {
            Popup(
                alignment = Alignment.TopEnd,
                onDismissRequest = { open = false },
                properties = PopupProperties(focusable = true)
            ) {
                Surface(
                    modifier = Modifier.padding(top = 36.dp).widthIn(max = 280.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    shadowElevation = 6.dp
                ) {
                    Column(
                        Modifier
                            .heightIn(max = 240.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(description, style = MaterialTheme.typography.bodySmall)
                        ModuleReadmeLink(githubRepo)
                    }
                }
            }
        }
    }
}

private fun requiresOf(moduleId: String, entry: CatalogEntry?): List<String> =
    ModuleDependencies.effective(moduleId, entry?.requires.orEmpty())

private suspend fun installSelected(
    context: Context,
    catalog: List<CatalogEntry>,
    selected: Set<String>,
    onStatus: (String) -> Unit
): String? {
    val byId = catalog.associateBy { it.moduleId }
    for (id in installOrder(selected, byId)) {
        val name = byId[id]?.displayName ?: id
        onStatus(uiStr(R.string.ui_onboarding_modules_installing, name))
        when (val result = withContext(Dispatchers.IO) { ModuleInstaller.install(context, id) }) {
            is ModuleInstallResult.Ok -> activate(context, id)
            is ModuleInstallResult.Err -> return result.message
        }
    }
    return null
}

private fun installOrder(selected: Set<String>, byId: Map<String, CatalogEntry>): List<String> {
    val remaining = selected.toMutableSet()
    val ordered = ArrayList<String>(selected.size)
    while (remaining.isNotEmpty()) {
        val ready = remaining.filter { id -> requiresOf(id, byId[id]).none { it in remaining } }
        if (ready.isEmpty()) {
            ordered.addAll(remaining)
            break
        }
        ordered.addAll(ready)
        remaining.removeAll(ready.toSet())
    }
    return ordered
}

private fun activate(context: Context, moduleId: String) {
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
    if (moduleId in ModuleIds.FRAME_GEN_IDS) FgEngineRegistry.refreshNative(context)
}
