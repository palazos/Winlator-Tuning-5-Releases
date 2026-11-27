package com.winlator.cmod.steampatches.api

import java.io.File

data class PatchedGame(
    val appId: Int,
    val title: String,
    val summary: String,
)

/** Byte patches for Steam game installs. The host owns the shortcut extra. */
interface SteamPatchesPlugin {
    /** Null when this module has no patch for [appId]. */
    fun summary(appId: Int): String?

    fun apply(gameDir: File, appId: Int)

    fun restore(gameDir: File, appId: Int)

    /** Older module builds do not override this and report no games. */
    fun patchedGames(): List<PatchedGame> = emptyList()
}

object SteamPatchesContract {
    const val PLUGIN_CLASS = "com.winlator.cmod.steampatches.plugin.SteamPatchesPluginImpl"
}
