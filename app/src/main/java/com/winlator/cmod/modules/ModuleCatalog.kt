package com.winlator.cmod.modules

import android.util.Log
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class CatalogEntry(
    val moduleId: String,
    val displayName: String,
    val description: String,
    val githubRepo: String,
    val releaseAsset: String,
    val author: String = "",
    val category: String = "",
    val requires: List<String> = emptyList()
)

/**
 * Remote Tuning Modules catalog (same idea as ComponentCatalog).
 * New modules can appear by editing catalog.json; host stubs (e.g. VpnBridge)
 * still ship in the APK when a module needs them.
 */
object ModuleCatalog {
    // Host integration for VPN (RoomVpnService, VpnBridge) remains in the APK.
    const val CATALOG_URL =
        "https://raw.githubusercontent.com/palazos/tuning-modules/main/catalog.json"

    private const val TAG = "TuningModules"

    @Volatile
    var entries: List<CatalogEntry> = emptyList()
        private set

    fun find(moduleId: String): CatalogEntry? = entries.find { it.moduleId == moduleId }

    fun latestReleaseApiUrl(entry: CatalogEntry): String =
        "https://api.github.com/repos/${entry.githubRepo}/releases/latest"

    /**
     * Public asset URL that does not need the GitHub API (avoids unauthenticated 403
     * rate limits). Follows redirects to the CDN with Content-Length.
     */
    fun latestDownloadUrl(entry: CatalogEntry): String =
        "https://github.com/${entry.githubRepo}/releases/latest/download/${entry.releaseAsset}"

    /** Fetch the remote catalog. On failure returns emptyList and clears [entries]. */
    fun load(): List<CatalogEntry> {
        val loaded = runCatching {
            val conn = (URL(CATALOG_URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 15_000
                setRequestProperty("User-Agent", "WinlatorTuning-Modules")
                setRequestProperty("Accept", "application/json")
            }
            if (conn.responseCode !in 200..299) {
                Log.w(TAG, "Catalog HTTP ${conn.responseCode}")
                return emptyList<CatalogEntry>().also { entries = it }
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            parse(body)
        }.onFailure {
            Log.w(TAG, "Catalog load failed: ${it.message}")
        }.getOrDefault(emptyList())
        entries = loaded
        return loaded
    }

    private fun parse(json: String): List<CatalogEntry> {
        val arr = JSONObject(json).optJSONArray("modules") ?: return emptyList()
        val out = ArrayList<CatalogEntry>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val id = o.optString("moduleId")
            val repo = o.optString("githubRepo")
            val asset = o.optString("releaseAsset")
            if (id.isBlank() || repo.isBlank() || asset.isBlank()) continue
            out.add(
                CatalogEntry(
                    moduleId = id,
                    displayName = o.optString("displayName").ifBlank { id },
                    description = o.optString("description"),
                    githubRepo = repo,
                    releaseAsset = asset,
                    author = o.optString("author"),
                    category = o.optString("category"),
                    requires = o.optJSONArray("requires")?.let { arr ->
                        buildList {
                            for (n in 0 until arr.length()) {
                                val id = arr.optString(n)
                                if (id.isNotBlank()) add(id)
                            }
                        }
                    }.orEmpty()
                )
            )
        }
        return out
    }
}
