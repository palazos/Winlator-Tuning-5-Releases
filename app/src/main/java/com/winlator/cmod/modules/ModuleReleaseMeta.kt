package com.winlator.cmod.modules

import android.util.Log
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/** Cached release asset sizes for the Tuning Modules UI (no GitHub API). */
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
            val size = headContentLength(ModuleCatalog.latestDownloadUrl(entry))
            if (size < 0) {
                Log.w(TAG, "No Content-Length for ${entry.moduleId}")
                return null
            }
            Info(tagName = null, assetBytes = size).also { cache[entry.moduleId] = it }
        }.onFailure {
            Log.w(TAG, "Release meta failed for ${entry.moduleId}: ${it.message}")
        }.getOrNull()
    }

    /** HEAD (or GET with Range) following redirects; returns -1 when unknown. */
    private fun headContentLength(url: String): Long {
        var current = url
        for (hop in 0 until 8) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 10_000
                readTimeout = 15_000
                requestMethod = "HEAD"
                setRequestProperty("User-Agent", "WinlatorTuning-Modules")
            }
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val next = conn.getHeaderField("Location") ?: return -1L
                    current = if (next.startsWith("http")) next else URL(URL(current), next).toString()
                    continue
                }
                if (code !in 200..299) {
                    Log.w(TAG, "Release HEAD HTTP $code for $current")
                    return -1L
                }
                val len = conn.contentLengthLong
                if (len >= 0) return len
                // Some CDNs omit length on HEAD; try a 1-byte range GET.
                return rangeContentLength(current)
            } finally {
                conn.disconnect()
            }
        }
        return -1L
    }

    private fun rangeContentLength(url: String): Long {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("User-Agent", "WinlatorTuning-Modules")
            setRequestProperty("Range", "bytes=0-0")
        }
        try {
            if (conn.responseCode !in 200..299 && conn.responseCode != 206) return -1L
            val range = conn.getHeaderField("Content-Range") // bytes 0-0/839605
            if (range != null) {
                val total = range.substringAfterLast('/').toLongOrNull()
                if (total != null && total >= 0) return total
            }
            return conn.contentLengthLong
        } finally {
            conn.disconnect()
        }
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
