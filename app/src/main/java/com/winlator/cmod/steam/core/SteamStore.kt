package com.winlator.cmod.steam.core

import android.content.Context

// Session and the library folder stay in app private prefs. The password is never stored.
object SteamStore {
    private const val PREFS = "steam_feature"
    private const val ACCOUNT = "account"
    private const val REFRESH = "refresh"
    private const val GUARD = "guard"
    private const val STEAM_ID = "steam_id"
    private const val LIBRARY_DIR = "library_dir"
    private const val CONTAINER_ID = "container_id"
    private const val DOWNLOAD_EFFORT = "download_effort"
    private const val DISABLED_DLC = "disabled_dlc"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun account(context: Context): String? = prefs(context).getString(ACCOUNT, null)?.ifEmpty { null }

    fun refreshToken(context: Context): String? = prefs(context).getString(REFRESH, null)?.ifEmpty { null }

    fun steamId(context: Context): String? = prefs(context).getString(STEAM_ID, null)?.ifEmpty { null }

    fun guardData(context: Context): String? = prefs(context).getString(GUARD, null)?.ifEmpty { null }

    fun libraryDir(context: Context): String? = prefs(context).getString(LIBRARY_DIR, null)?.ifEmpty { null }

    fun containerId(context: Context): Int = prefs(context).getInt(CONTAINER_ID, -1)

    fun saveSession(context: Context, account: String, refreshToken: String, steamId: String, guardData: String?) {
        prefs(context).edit()
            .putString(ACCOUNT, account)
            .putString(REFRESH, refreshToken)
            .putString(STEAM_ID, steamId)
            .putString(GUARD, guardData ?: prefs(context).getString(GUARD, null))
            .apply()
    }

    fun saveLibraryDir(context: Context, path: String) {
        prefs(context).edit().putString(LIBRARY_DIR, path).apply()
    }

    fun downloadEffort(context: Context): String? =
        prefs(context).getString(DOWNLOAD_EFFORT, null)?.ifEmpty { null }

    fun saveDownloadEffort(context: Context, effort: String) {
        prefs(context).edit().putString(DOWNLOAD_EFFORT, effort).apply()
    }

    // App id to the DLC app ids the user turned off. Missing ids stay selected.
    fun disabledDlc(context: Context): Map<Int, Set<Int>> {
        val text = prefs(context).getString(DISABLED_DLC, null).orEmpty()
        if (text.isEmpty()) return emptyMap()
        val disabled = HashMap<Int, Set<Int>>()
        for (entry in text.split(';')) {
            val parts = entry.split('=', limit = 2)
            if (parts.size != 2) continue
            val appId = parts[0].toIntOrNull() ?: continue
            val ids = parts[1].split(',').mapNotNull { it.toIntOrNull() }.toSet()
            if (ids.isNotEmpty()) disabled[appId] = ids
        }
        return disabled
    }

    fun saveDisabledDlc(context: Context, disabled: Map<Int, Set<Int>>) {
        val text = disabled.entries
            .filter { it.value.isNotEmpty() }
            .joinToString(";") { (appId, ids) -> "$appId=" + ids.joinToString(",") }
        prefs(context).edit().putString(DISABLED_DLC, text).apply()
    }

    fun saveContainerId(context: Context, id: Int) {
        prefs(context).edit().putInt(CONTAINER_ID, id).apply()
    }

    fun clearSession(context: Context) {
        prefs(context).edit()
            .remove(ACCOUNT)
            .remove(REFRESH)
            .remove(GUARD)
            .remove(STEAM_ID)
            .apply()
    }
}
