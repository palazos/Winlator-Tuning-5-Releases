package com.winlator.cmod.modules

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Observable installed-module set and UI contributions for Compose / menu rebuilds.
 */
object ModuleRegistry {
    private val installed = MutableStateFlow<Set<String>>(emptySet())
    private val manifests = MutableStateFlow<Map<String, ModuleManifest>>(emptyMap())

    val installedIds: StateFlow<Set<String>> = installed.asStateFlow()

    @JvmStatic
    fun refresh(context: Context) {
        val app = context.applicationContext
        val ids = ModuleStore.installedIds(app)
        installed.value = ids
        manifests.value = ids.mapNotNull { id ->
            ModuleStore.readManifest(app, id)?.let { id to it }
        }.toMap()
    }

    @JvmStatic
    fun isInstalled(moduleId: String): Boolean = installed.value.contains(moduleId)

    @JvmStatic
    fun contributionsFor(slot: String): List<UiContribution> {
        return manifests.value.values
            .flatMap { it.uiContributions }
            .filter { it.slot == slot }
            .sortedBy { it.order }
    }

    @JvmStatic
    fun contributes(slot: String, contributionId: String): Boolean =
        contributionsFor(slot).any { it.id == contributionId }
}
