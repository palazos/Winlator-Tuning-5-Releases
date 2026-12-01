package com.winlator.cmod.modules

/**
 * Origin is where the feature comes from: Tuning, Ludashi, an emulator, or the author.
 * Catalog fields win; these ids cover the modules already published.
 */
object ModuleTaxonomy {
    const val AUTHOR_OURS = "Tuning"
    const val AUTHOR_UPSTREAM = "Ludashi"
    const val AUTHOR_LSFG = "Eden"
    const val AUTHOR_WFG = "qwertypower"
    const val AUTHOR_BANNERLATOR = "Bannerlator"

    const val CATEGORY_FRAME_GEN = "Frame Gen"
    const val CATEGORY_INPUT = "Input"
    const val CATEGORY_NETWORK = "Network"
    const val CATEGORY_STORES = "Stores"
    const val CATEGORY_AUDIO = "Audio"

    private val categoryOrder = listOf(
        CATEGORY_FRAME_GEN,
        CATEGORY_INPUT,
        CATEGORY_NETWORK,
        CATEGORY_STORES,
        CATEGORY_AUDIO
    )

    fun authorOf(moduleId: String): String = when (moduleId) {
        ModuleIds.VPN, ModuleIds.TOUCHSIM, ModuleIds.CONTROLLER_IMPROVES, ModuleIds.FG_TUNING, ModuleIds.STEAMPATCHES, ModuleIds.GYRO -> AUTHOR_OURS
        ModuleIds.STORES -> AUTHOR_UPSTREAM
        ModuleIds.FG_LSFG -> AUTHOR_LSFG
        ModuleIds.FG_WFG -> AUTHOR_WFG
        ModuleIds.DIRECTAUDIO -> AUTHOR_BANNERLATOR
        else -> ""
    }

    fun authorRank(name: String): Int = when (name) {
        AUTHOR_OURS -> 0
        AUTHOR_UPSTREAM -> 1
        AUTHOR_LSFG -> 2
        AUTHOR_WFG -> 3
        AUTHOR_BANNERLATOR -> 4
        else -> 5
    }

    fun categoryOf(moduleId: String): String = when (moduleId) {
        ModuleIds.FG_TUNING, ModuleIds.FG_LSFG, ModuleIds.FG_WFG -> CATEGORY_FRAME_GEN
        ModuleIds.TOUCHSIM, ModuleIds.CONTROLLER_IMPROVES, ModuleIds.GYRO -> CATEGORY_INPUT
        ModuleIds.VPN -> CATEGORY_NETWORK
        ModuleIds.STORES, ModuleIds.STEAMPATCHES -> CATEGORY_STORES
        ModuleIds.DIRECTAUDIO -> CATEGORY_AUDIO
        else -> "Other"
    }

    fun sortedCategories(names: Collection<String>): List<String> {
        val known = categoryOrder.filter { it in names }
        val extra = names.filter { it !in categoryOrder }.sorted()
        return known + extra
    }
}

fun CatalogEntry.authorLabel(): String = author.ifBlank { ModuleTaxonomy.authorOf(moduleId) }

fun CatalogEntry.categoryLabel(): String = category.ifBlank { ModuleTaxonomy.categoryOf(moduleId) }
