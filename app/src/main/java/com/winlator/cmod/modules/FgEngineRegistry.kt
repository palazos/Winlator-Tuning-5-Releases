package com.winlator.cmod.modules

import android.content.Context
import com.winlator.cmod.modules.runtime.FgNativeBridge
import com.winlator.cmod.widget.FrameGenEngine

/**
 * Frame Gen engines available from installed modules (`engineSlot=frameGen`).
 * Feeds the sidebar / settings spinner.
 */
object FgEngineRegistry {
    data class EngineOption(val id: String, val label: String, val moduleId: String)

    private val catalog = listOf(
        EngineOption(FrameGenEngine.TUNING, "Tuning FG", ModuleIds.FG_TUNING),
        EngineOption(FrameGenEngine.LSFG, "LSFG", ModuleIds.FG_LSFG),
        EngineOption(FrameGenEngine.WFG, "WFG", ModuleIds.FG_WFG)
    )

    @JvmStatic
    fun installedOptions(context: Context): List<EngineOption> {
        val app = context.applicationContext
        return catalog.filter { ModuleStore.isInstalled(app, it.moduleId) }
    }

    @JvmStatic
    fun labels(context: Context): Array<String> =
        installedOptions(context).map { it.label }.toTypedArray()

    @JvmStatic
    fun ids(context: Context): Array<String> =
        installedOptions(context).map { it.id }.toTypedArray()

    @JvmStatic
    fun indexOf(context: Context, engineId: String): Int {
        val list = installedOptions(context)
        val normalized = FrameGenEngine.normalize(engineId)
        val idx = list.indexOfFirst { it.id == normalized }
        return if (idx >= 0) idx else 0
    }

    @JvmStatic
    fun idAt(context: Context, index: Int): String {
        val list = installedOptions(context)
        if (list.isEmpty()) return FrameGenEngine.TUNING
        return list.getOrNull(index)?.id ?: list.first().id
    }

    /** Prefer the requested engine if installed; otherwise the first installed; else tuning. */
    @JvmStatic
    fun resolve(context: Context, requested: String): String {
        val opts = installedOptions(context)
        if (opts.isEmpty()) return FrameGenEngine.normalize(requested)
        val want = FrameGenEngine.normalize(requested)
        if (opts.any { it.id == want }) return want
        return opts.first().id
    }

    @JvmStatic
    fun refreshNative(context: Context) {
        FgNativeBridge.reload(context)
    }
}
