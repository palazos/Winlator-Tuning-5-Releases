package com.winlator.cmod.modules

import android.util.Log
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/** Cached GitHub Release asset sizes for the Tuning Modules UI. */
object ModuleReleaseMeta {
    private const val TAG = "TuningModules"

    data class Info(
        val tagName: String?,
        val assetBytes: Long
    )

    private val cache = ConcurrentHashMap<String, Info>()

    fun cached(moduleId: String): Info? = cache[moduleId]

    fun fetch(entry: CatalogEntry): Info? {
        cache[entry.moduleId]?.let { return it }
        return runCatching {
            val conn = (URL(ModuleCatalog.latestReleaseApiUrl(entry)).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 15_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "WinlatorTuning-Modules")
            }
            if (conn.responseCode !in 200..299) {
                Log.w(TAG, "Release meta HTTP ${conn.responseCode} for ${entry.moduleId}")
                return null
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val assets = json.optJSONArray("assets") ?: return null
            var size = -1L
            for (i in 0 until assets.length()) {
                val asset = assets.getJSONObject(i)
                if (asset.getString("name") == entry.releaseAsset) {
                    size = asset.getLong("size")
                    break
                }
            }
            if (size < 0) return null
            Info(tagName = json.optString("tag_name").ifBlank { null }, assetBytes = size)
                .also { cache[entry.moduleId] = it }
        }.onFailure {
            Log.w(TAG, "Release meta failed for ${entry.moduleId}: ${it.message}")
        }.getOrNull()
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024) {
            val value = if (kb >= 100) kb.toInt().toString() else String.format("%.1f", kb).trimEnd('0').trimEnd('.')
            return "$value KB"
        }
        val mb = kb / 1024.0
        val value = if (mb >= 100) mb.toInt().toString() else String.format("%.2f", mb).trimEnd('0').trimEnd('.')
        return "$value MB"
    }
}
