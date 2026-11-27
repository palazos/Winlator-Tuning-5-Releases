package com.winlator.cmod.modules

import android.content.Context

/**
 * A required module id is satisfied by any installed version.
 * The product list covers modules the catalog has not published yet.
 */
object ModuleDependencies {
    fun requires(moduleId: String): List<String> = when (moduleId) {
        ModuleIds.STEAMPATCHES -> listOf(ModuleIds.STORES)
        else -> emptyList()
    }

    fun effective(moduleId: String, declared: List<String> = emptyList()): List<String> =
        (requires(moduleId) + declared).distinct()

    fun missing(context: Context, moduleId: String, declared: List<String> = emptyList()): List<String> =
        effective(moduleId, declared).filter { !ModuleStore.isInstalled(context, it) }

    /** Installed modules that list [moduleId] as a requirement. */
    fun dependents(context: Context, moduleId: String): List<String> =
        ModuleStore.installedIds(context).filter { other ->
            other != moduleId && moduleId in effective(
                other,
                ModuleStore.readManifest(context, other)?.requires.orEmpty()
            )
        }

    fun displayName(context: Context, moduleId: String): String =
        ModuleCatalog.find(moduleId)?.displayName
            ?: ModuleStore.readManifest(context, moduleId)?.displayName
            ?: fallbackName(moduleId)

    private fun fallbackName(moduleId: String): String = when (moduleId) {
        ModuleIds.STORES -> "Stores"
        ModuleIds.STEAMPATCHES -> "Steam Game Patches"
        ModuleIds.CONTROLLER_IMPROVES -> "Tuning Controller Improves"
        else -> moduleId
    }
}
