package com.winlator.cmod.stores.plugin

import android.content.Context
import com.winlator.cmod.container.Container
import com.winlator.cmod.gog.GogGame
import com.winlator.cmod.gog.GogLibrary
import com.winlator.cmod.steam.SteamGames
import com.winlator.cmod.steam.SteamStorage
import com.winlator.cmod.steam.SteamSession
import com.winlator.cmod.stores.LudashiStore
import com.winlator.cmod.stores.StoreDownloadPreferences
import com.winlator.cmod.stores.StoreGame
import com.winlator.cmod.stores.StoreInstalls
import com.winlator.cmod.stores.api.StoreStorageNode
import org.json.JSONObject
import java.io.File
import java.nio.file.Files

/** Storage-screen entries owned by the stores; the host maps [StoreStorageNode.category] to its own enum. */
internal object StoresStorage {
    private fun json(file: File) = runCatching { JSONObject(file.readText()) }.getOrNull()
    private fun records(root: File) = root.listFiles().orEmpty().filter { it.isFile && it.extension == "json" }

    fun nodes(context: Context, containers: List<Container>): List<StoreStorageNode> {
        val files = context.filesDir
        val result = mutableListOf<StoreStorageNode>()
        fun node(file: File, category: String, title: String, source: String = "", id: String = "", removable: Boolean = false, artwork: String = "") {
            if (file.exists() && !Files.isSymbolicLink(file.toPath())) result.add(StoreStorageNode(file.canonicalFile, category, title, source, id, removable, artwork))
        }
        node(File(files, "steam-library/common"), "DOWNLOADS", "Steam")
        for (record in records(File(files, "steam-library"))) {
            val id = record.nameWithoutExtension.toIntOrNull() ?: continue
            val data = json(record) ?: continue
            runCatching {
                val dir = SteamStorage.directory(context, data)
                val root = SteamStorage.installationRoot(context, data)
                require(dir.toPath().startsWith(root.toPath()) && dir != root && dir.parentFile == root)
                node(dir, "GAMES", data.optJSONObject("common")?.optString("name").orEmpty().ifBlank { dir.name }, "steam", id.toString(), true, "https://shared.steamstatic.com/store_item_assets/steam/apps/$id/header.jpg")
            }
        }
        val prefs = context.getSharedPreferences("steam-settings", 0)
        prefs.all.filterKeys { it.startsWith("pending-root-") }.forEach { (key, value) ->
            val id = key.removePrefix("pending-root-").toIntOrNull() ?: return@forEach
            if (!File(files, "steam-library/$id.json").exists()) {
                val name = prefs.getString("pending-name-$id", null) ?: SteamSession.downloadName.takeIf { SteamSession.downloadId == id } ?: return@forEach
                val root = File(value as? String ?: return@forEach).canonicalFile
                val target = File(root, name)
                if (target.canonicalFile.parentFile == root) node(target, "DOWNLOADS", name, "steam-partial", id.toString(), true)
            }
        }
        for (record in records(File(files, "gog-installed"))) {
            val data = json(record) ?: continue
            val id = record.nameWithoutExtension
            val container = containers.find { it.id == data.optInt("container") } ?: continue
            val expected = File(container.rootDir, ".wine/drive_c/GOG Games/Ludashi-$id")
            if (id.toLongOrNull()?.let { it > 0 } == true && File(data.optString("path")).canonicalFile == expected.canonicalFile)
                node(expected, "GAMES", data.optString("title").ifBlank { "GOG-$id" }, "gog", id, true, File(context.cacheDir, "gog-art/$id.jpg").takeIf { it.isFile }?.path ?: runCatching { GogGame.imageUrl(data.optString("image")) }.getOrDefault(""))
        }
        val store = LudashiStore.ITCH
        for (record in records(File(files, "ludashi-stores/itch/installed"))) {
            val data = json(record) ?: continue
            runCatching {
                val game = StoreGame.parse(data.getJSONObject("game"))
                val container = containers.find { it.id == data.optInt("container") } ?: return@runCatching
                val expected = File(container.rootDir, ".wine/drive_c/Ludashi Games/itch-${game.key}")
                if (game.store == store && File(data.optString("path")).canonicalFile == expected.canonicalFile)
                    node(expected, "GAMES", game.title, "itch", game.key, true, game.image.ifBlank { File(context.cacheDir, "itch-art/${game.key}.jpg").path })
            }
        }
        node(File(files, "store-transfers"), "DOWNLOADS", "itch.io")
        val partialRoots = listOf(File(files, "store-transfers"), StoreDownloadPreferences.folder(context, "itch"), StoreDownloadPreferences.folder(context, "gog"))
        val gogNames = records(File(files, "gog-transfers")).associate { it.nameWithoutExtension to json(it)?.optString("title").orEmpty() }
        partialRoots.forEach { root ->
            root.listFiles().orEmpty().filter { it.isDirectory && !Files.isSymbolicLink(it.toPath()) }.forEach { folder ->
                val itch = folder.name.matches(Regex("itch-[0-9a-f]{32}-[0-9a-f-]{36}"))
                val gog = folder.name in gogNames && folder.name.toLongOrNull()?.let { it > 0 } == true
                if (itch || gog) node(folder, "DOWNLOADS", if (gog) gogNames.getValue(folder.name).ifBlank { "GOG" } else "itch.io", "partial", folder.canonicalPath, true)
            }
        }
        return result
    }

    fun remove(context: Context, source: String, id: String, fileName: String): Boolean {
        when (source) {
            "steam" -> SteamGames.uninstall(context, id.toInt())
            "gog" -> GogLibrary.uninstall(context, id, JSONObject(File(context.filesDir, "gog-installed/$id.json").readText()))
            "itch" -> StoreInstalls.uninstall(context, JSONObject(File(context.filesDir, "ludashi-stores/itch/installed/$id.json").readText()))
            "steam-partial" -> SteamStorage.removePending(context, id.toInt(), fileName)
            else -> return false
        }
        return true
    }
}
