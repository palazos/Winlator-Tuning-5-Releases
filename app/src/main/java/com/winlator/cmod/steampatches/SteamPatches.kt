package com.winlator.cmod.steampatches

import com.winlator.cmod.R
import com.winlator.cmod.container.Shortcut
import com.winlator.cmod.modules.runtime.SteamPatchesBridge
import java.io.File

// Stays in the APK: the stores dex calls this class by name, and its ClassLoader
// is parent-first, so a same-named class in the patches module would never load.
// The bytes live in the module. Without it, summaries are hidden and apply is a no-op.
object SteamPatches {
    const val EXTRA = "steamPatches"

    // Resource ids the already published stores module still passes to uiStr().
    private val legacySummary = mapOf(
        2080820 to R.string.steampatches_squad_blast,
    )

    @JvmStatic
    fun available(appId: Int): Boolean = summaryText(appId) != null

    @JvmStatic
    fun summary(appId: Int): Int? {
        if (summaryText(appId) == null) return null
        return legacySummary[appId]
    }

    @JvmStatic
    fun summaryText(appId: Int): String? = SteamPatchesBridge.summary(appId)

    @JvmStatic
    fun enabled(shortcut: Shortcut?): Boolean = shortcut?.getExtra(EXTRA, "1") != "0"

    @JvmStatic
    fun apply(gameDir: File, appId: Int) {
        SteamPatchesBridge.apply(gameDir, appId)
    }

    @JvmStatic
    fun restore(gameDir: File, appId: Int) {
        SteamPatchesBridge.restore(gameDir, appId)
    }
}
