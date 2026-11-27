package com.winlator.cmod.stores.plugin

import android.content.Context
import androidx.compose.runtime.Composable
import com.winlator.cmod.steam.SteamGameInfoPanel
import com.winlator.cmod.steam.SteamGames
import com.winlator.cmod.steam.SteamLaunch
import com.winlator.cmod.steam.SteamLibrary
import com.winlator.cmod.steam.SteamSession
import com.winlator.cmod.steam.SteamSettings
import com.winlator.cmod.steam.SteamUserData
import com.winlator.cmod.steam.rememberSteamArtwork
import com.winlator.cmod.stores.api.StoreModeProgress
import com.winlator.cmod.stores.api.StoresDetailHooks
import org.json.JSONObject

internal object StoresDetailHooksImpl : StoresDetailHooks {
    override val shortcutRevision: Int get() = SteamGames.version
    override fun steamShortcut(context: Context, appId: Int): Any? = SteamGames.shortcut(context, appId)

    @Composable
    override fun steamArtwork(appId: Int, kind: String): String? = rememberSteamArtwork(appId, kind)

    @Composable
    override fun userDataRevision(): Int = SteamUserData.contentRevision.intValue

    override fun steamPlayData(context: Context, appId: Int): JSONObject? = SteamUserData.game(context, appId)
    override fun steamMode(context: Context, appId: Int): String = SteamSettings.mode(context, appId)

    @Composable
    override fun InfoPanel(appId: Int, landscape: Boolean, onArtwork: Boolean) =
        SteamGameInfoPanel(appId, landscape = landscape, onArtwork = onArtwork)

    override fun exportShortcut(context: Context, appId: Int) = SteamLibrary.exportShortcut(context, appId)

    override fun modeStatus(appId: Int): StoreModeProgress? =
        SteamLaunch.modeStatus(appId)?.let { StoreModeProgress(it.stage, it.done, it.total, it.busy, it.error) }

    override fun gameActive(): Boolean = SteamSession.gameActive
}
