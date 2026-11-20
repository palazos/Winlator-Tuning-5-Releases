package com.winlator.cmod.modules

import android.content.Context
import com.winlator.cmod.modules.runtime.FgNativeBridge
import com.winlator.cmod.widget.FrameGenEngine

/**
 * Frame Gen engines available from installed modules (`engineSlot=frameGen`).
 * Feeds the sidebar / settings spinner — never invents engines that are not installed.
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
    fun anyInstalled(context: Context): Boolean = installedOptions(context).isNotEmpty()

    @JvmStatic
    fun isInstalled(context: Context, engineId: String): Boolean {
        val id = FrameGenEngine.normalize(engineId)
        if (id.isEmpty()) return false
        return installedOptions(context).any { it.id == id }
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
        if (list.isEmpty()) return -1
        val normalized = FrameGenEngine.normalize(engineId)
        return list.indexOfFirst { it.id == normalized }
    }

    @JvmStatic
    fun idAt(context: Context, index: Int): String {
        val list = installedOptions(context)
        if (list.isEmpty()) return FrameGenEngine.NONE
        return list.getOrNull(index)?.id ?: FrameGenEngine.NONE
    }

    /** Installed engine matching [requested], else first installed, else none. */
    @JvmStatic
    fun resolve(context: Context, requested: String): String {
        val opts = installedOptions(context)
        if (opts.isEmpty()) return FrameGenEngine.NONE
        val want = FrameGenEngine.normalize(requested)
        if (want.isNotEmpty() && opts.any { it.id == want }) return want
        return opts.first().id
    }

    @JvmStatic
    @JvmOverloads
    fun refreshNative(context: Context, preferXpp: Int = FgNativeBridge.PREFER_XPP_AUTO) {
        FgNativeBridge.reload(context, preferXpp)
    }
}
