package com.winlator.cmod.steam.library

import `in`.dragonbra.javasteam.types.KeyValue

// The depots the installer actually fetches: Windows, English, and 64-bit
// when the game publishes one. A 32-bit depot is kept only when it is the
// only Windows build. A depot tied to a DLC app is included when that app
// is in the account's licenses. Halo's campaigns are stored that way, and
// the downloader fetches them, so leaving them out ends the bar at the base depot.
internal data class SteamDepotPin(
    val id: Int,
    val manifest: String,
    val size: Long,
    val dlcAppId: Int = 0,
    val name: String = "",
)

// Steam names this folder under steamapps/common. The installer uses the same
// name directly inside the library the user picked.
internal fun installDirName(depots: KeyValue, config: KeyValue): String {
    val name = depots["installdir"].asString()?.trim().orEmpty()
        .ifBlank { config["installdir"].asString()?.trim().orEmpty() }
    val cleaned = name.replace('\\', '/').trim('/')
    if (cleaned.isEmpty() || cleaned.contains("..") || cleaned.contains('/')) return ""
    if (cleaned.startsWith(".")) return ""
    return cleaned
}

internal fun windowsDepots(depots: KeyValue, licensed: Set<Int> = emptySet()): List<SteamDepotPin> {
    val matched = ArrayList<Pair<KeyValue, Int>>()
    var hasWideDepot = false
    for (depot in depots.children) {
        val id = depot.name?.toIntOrNull() ?: continue
        if (!countsForInstall(depot, licensed)) continue
        val arch = depot["config"]["osarch"].asString()?.trim()?.lowercase().orEmpty()
        if (arch != "32") hasWideDepot = true
        matched.add(depot to id)
    }
    val pins = ArrayList<SteamDepotPin>()
    for ((depot, id) in matched) {
        val arch = depot["config"]["osarch"].asString()?.trim()?.lowercase().orEmpty()
        if (arch == "32" && hasWideDepot) continue
        val manifest = depot["manifests"]["public"]["gid"].asString()?.trim().orEmpty()
        val size = depotBytes(depot) ?: 0L
        val shared = !depot["depotfromapp"].asString().isNullOrBlank()
        if (manifest.isEmpty() && size <= 0L && !shared) continue
        val dlc = depot["dlcappid"].asString()?.trim()?.toIntOrNull() ?: 0
        val name = depot["name"].asString()?.trim().orEmpty()
        pins.add(SteamDepotPin(id, manifest, size, dlc, name))
    }
    return pins
}

private fun countsForInstall(depot: KeyValue, licensed: Set<Int>): Boolean {
    val dlc = depot["dlcappid"].asString()?.trim()?.toIntOrNull() ?: 0
    if (dlc > 0 && dlc !in licensed) return false
    val config = depot["config"]
    val os = config["oslist"].asString()?.lowercase().orEmpty()
    if (os.isNotEmpty() && !os.split(',').any { it.trim() == "windows" }) return false
    val language = config["language"].asString()?.trim()?.lowercase().orEmpty()
    if (language.isNotEmpty() && language != "english") return false
    val lowViolence = config["lowviolence"].asString()?.trim()?.lowercase().orEmpty()
    return lowViolence != "1" && lowViolence != "true"
}

private fun depotBytes(depot: KeyValue): Long? {
    val manifest = depot["manifests"]["public"]
    val size = manifest["size"].asString()?.trim()?.toLongOrNull()
    if (size != null && size > 0) return size
    return depot["maxsize"].asString()?.trim()?.toLongOrNull()?.takeIf { it > 0 }
}
