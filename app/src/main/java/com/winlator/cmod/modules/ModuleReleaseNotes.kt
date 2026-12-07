package com.winlator.cmod.modules

import android.util.Log
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/** Latest release notes from the public GitHub release page. No GitHub API. */
object ModuleReleaseNotes {
    private const val TAG = "TuningModules"
    private const val MAX_PAGE = 1_000_000
    private val repoPattern = Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")

    data class Notes(val version: String, val body: String)

    private val cache = ConcurrentHashMap<String, Notes>()

    fun fetch(repo: String): Notes? {
        if (!repoPattern.matches(repo)) return null
        cache[repo]?.let { return it }
        return runCatching {
            val page = loadReleasePage("https://github.com/$repo/releases/latest") ?: return null
            val version = releaseTag(page.url).orEmpty()
            Notes(version, releaseNotesText(page.html)).also { cache[repo] = it }
        }.onFailure {
            Log.w(TAG, "Release notes failed for $repo: ${it.message}")
        }.getOrNull()
    }

    private data class Page(val url: String, val html: String)

    private fun loadReleasePage(start: String): Page? {
        var current = start
        repeat(6) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 10_000
                readTimeout = 15_000
                setRequestProperty("User-Agent", "WinlatorTuning-Modules")
                setRequestProperty("Accept", "text/html")
            }
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val next = conn.getHeaderField("Location") ?: return null
                    val absolute = if (next.startsWith("http")) next else URL(URL(current), next).toString()
                    if (!absolute.startsWith("https://github.com/")) return null
                    current = absolute
                    return@repeat
                }
                if (code !in 200..299) {
                    Log.w(TAG, "Release notes HTTP $code")
                    return null
                }
                val html = conn.inputStream.bufferedReader().use { reader ->
                    val out = StringBuilder()
                    val buf = CharArray(8192)
                    while (out.length < MAX_PAGE) {
                        val n = reader.read(buf)
                        if (n < 0) break
                        out.append(buf, 0, n)
                    }
                    out.toString()
                }
                return Page(current, html)
            } finally {
                conn.disconnect()
            }
        }
        return null
    }
}

internal fun releaseTag(url: String): String? {
    val marker = "/releases/tag/"
    val start = url.indexOf(marker)
    if (start < 0) return null
    return url.substring(start + marker.length).substringBefore('/').substringBefore('?').ifBlank { null }
}

internal fun releaseNotesText(html: String): String {
    val marker = "data-test-selector=\"body-content\""
    val markerAt = html.indexOf(marker)
    if (markerAt < 0) return ""
    val open = html.indexOf('>', markerAt)
    if (open < 0) return ""
    var depth = 1
    var pos = open + 1
    val innerStart = pos
    while (pos < html.length && depth > 0) {
        val nextOpen = html.indexOf("<div", pos)
        val nextClose = html.indexOf("</div>", pos)
        if (nextClose < 0) return ""
        if (nextOpen in 0 until nextClose) {
            depth++
            pos = nextOpen + 4
        } else {
            depth--
            if (depth == 0) return htmlToPlain(html.substring(innerStart, nextClose))
            pos = nextClose + 6
        }
    }
    return ""
}

private fun htmlToPlain(raw: String): String {
    val withBreaks = raw
        .replace(Regex("(?i)<br\\s*/?>"), "\n")
        .replace(Regex("(?i)</(p|h[1-6]|tr)>"), "\n")
        .replace(Regex("(?i)<li[^>]*>"), "\n• ")
        .replace(Regex("(?i)</(ul|ol)>"), "\n")
    val stripped = withBreaks.replace(Regex("<[^>]+>"), "")
    return decodeEntities(stripped)
        .lines()
        .joinToString("\n") { it.trim() }
        .replace(Regex("\n{3,}"), "\n\n")
        .trim()
}

private fun decodeEntities(text: String): String {
    val named = text
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
    return Regex("&#(x?[0-9a-fA-F]+);").replace(named) { match ->
        val token = match.groupValues[1]
        val code = if (token.startsWith("x") || token.startsWith("X")) token.drop(1).toIntOrNull(16) else token.toIntOrNull()
        code?.toChar()?.toString() ?: match.value
    }
}
