package com.winlator.cmod.storage

import android.content.Context
import android.os.Environment
import com.winlator.cmod.container.ContainerManager
import com.winlator.cmod.core.ContainerSessionGate
import com.winlator.cmod.modules.runtime.StoresBridge
import org.json.JSONObject
import java.io.File
import java.nio.file.Files

internal object StorageRepository {
    @Volatile var cached: StorageSnapshot? = null
    private fun json(file: File) = runCatching { JSONObject(file.readText()) }.getOrNull()
    private fun records(root: File) = root.listFiles().orEmpty().filter { it.isFile && it.extension == "json" }
    fun busy() = ContainerSessionGate.anyBusy() || com.winlator.cmod.components.ComponentDownloads.busy || com.winlator.cmod.contents.Downloader.isBusy() || StoresBridge.storageBusy()
    fun caches(context: Context) = (listOf(context.cacheDir, context.codeCacheDir) + context.externalCacheDirs.filterNotNull()).distinctBy { it.canonicalPath }
    private fun targets(context: Context): List<StorageTarget> {
        val files = context.filesDir
        val result = mutableListOf<StorageTarget>()
        fun node(file: File, category: StorageCategory, title: String, source: String = "", id: String = "", removable: Boolean = false, artwork: String = "") {
            if (file.exists() && !Files.isSymbolicLink(file.toPath())) result.add(StorageTarget(file.canonicalFile, category, title, source, id, removable, artwork))
        }
        caches(context).forEach { node(it, StorageCategory.CACHE, it.name, "cache", removable = true) }
        val manager = com.winlator.cmod.contents.ContentsManager(context).apply { syncContents() }
        for (type in com.winlator.cmod.contents.ContentProfile.ContentType.values()) {
            manager.getInstalledProfiles(type).forEach { profile ->
                node(com.winlator.cmod.contents.ContentsManager.getInstallDir(context, profile), StorageCategory.COMPONENTS,
                    "$type · ${profile.verName}", "component", com.winlator.cmod.contents.ContentsManager.getEntryName(profile), true)
            }
        }
        com.winlator.cmod.core.ProtonPackageManager.getInstalledIdentifiers(context).forEach { id ->
            node(com.winlator.cmod.core.ProtonPackageManager.getInstallDir(context, id), StorageCategory.COMPONENTS, id, "proton", id, true)
        }
        File(files, "contents/adrenotools").listFiles().orEmpty().filter { it.isDirectory && File(it, "meta.json").isFile }.forEach {
            node(it, StorageCategory.COMPONENTS, json(File(it, "meta.json"))?.optString("name").orEmpty().ifBlank { it.name }, "driver", it.name, true)
        }
        File(files, "opengl-bundled-v1").listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith('.') }.forEach {
            node(it, StorageCategory.COMPONENTS, it.name, "bundled-gl", it.name, true)
        }
        val containers = ContainerManager(context).containers
        containers.forEach { node(it.rootDir, StorageCategory.CONTAINERS, it.name, "container", it.id.toString(), true) }
        StoresBridge.storageNodes(context, containers).forEach { n ->
            val category = runCatching { StorageCategory.valueOf(n.category) }.getOrDefault(StorageCategory.OTHER)
            node(n.file, category, n.title, n.source, n.id, n.removable, n.artwork)
        }
        node(File(files, "tmp"), StorageCategory.DOWNLOADS, "Component installers")
        node(File(files, "logs"), StorageCategory.LOGS, "Ludashi logs", "logs", removable = true)
        val logPreference = androidx.preference.PreferenceManager.getDefaultSharedPreferences(context).getString("winlator_path_uri", null)
        val publicRoot = logPreference?.let { com.winlator.cmod.core.FileUtils.getFilePathFromUri(context, android.net.Uri.parse(it)) }
            ?: com.winlator.cmod.SettingsFragment.DEFAULT_WINLATOR_PATH
        val publicLogs = File(publicRoot, "logs")
        node(publicLogs, StorageCategory.LOGS, "Ludashi logs")
        publicLogs.listFiles().orEmpty().filter { it.isFile && it.extension.lowercase() in listOf("txt", "log") }.forEach { log ->
            node(log, StorageCategory.LOGS, log.name, "log", removable = true)
        }
        val saves = File(Environment.getExternalStorageDirectory(), "Winlator/Saves")
        node(saves, StorageCategory.BACKUPS, "Saves")
        saves.listFiles().orEmpty().filter { it.isDirectory && !Files.isSymbolicLink(it.toPath()) }.forEach { game ->
            game.listFiles().orEmpty().filter { it.isFile && it.extension.equals("zip", true) }.forEach { backup -> node(backup, StorageCategory.BACKUPS, "${game.name} · ${backup.name}", "backup", removable = true) }
        }
        return result
    }
    fun scan(context: Context, check: () -> Unit): StorageSnapshot {
        val targets = targets(context)
        return StorageScanner.measure(targets.map { it.file }, targets, check).let { StorageSnapshot(it.entries.filter { e -> e.target.category !in listOf(StorageCategory.SYSTEM, StorageCategory.OTHER) }, it.unreadable) }.also { cached = it }
    }
    fun remove(context: Context, entry: StorageEntry) {
        check(!busy()) { com.winlator.cmod.ui.uiStr(com.winlator.cmod.R.string.storage_busy) }
        val target = targets(context).find { it.file.canonicalFile == entry.target.file.canonicalFile && it.source == entry.target.source && it.removable }
            ?: error("This storage entry is no longer available")
        when (target.source) {
            "steam", "gog", "itch" -> check(StoresBridge.removeStorageEntry(context, target.source, target.id, target.file.name)) { "Stores module is not installed" }
            else -> {
                check(ContainerSessionGate.maintain()) { "A container is busy" }
                try {
                    when (target.source) {
                        "cache", "logs", "partial" -> {
                            val keep = targets(context).filter { it.category in listOf(StorageCategory.GAMES, StorageCategory.COMPONENTS, StorageCategory.CONTAINERS, StorageCategory.BACKUPS) }.map { it.file }
                            StorageScanner.clear(target.file, keep)
                            if (target.source == "partial") target.file.delete()
                        }
                        "container" -> {
                            val manager = ContainerManager(context)
                            val container = manager.containers.first { it.id.toString() == target.id }
                            manager.removeContainer(container)
                            check(!container.rootDir.exists()) { "Could not remove the container" }
                        }
                        "component" -> {
                            val manager = com.winlator.cmod.contents.ContentsManager(context).apply { syncContents() }
                            val profile = manager.getProfileByEntryName(target.id) ?: error("Component is no longer installed")
                            check(com.winlator.cmod.core.WineRuntimeGuard.canRemove(context, profile)) { "This runtime is used by a container" }
                            manager.removeContent(profile)
                            check(!target.file.exists()) { "Could not remove the component" }
                        }
                        "proton" -> {
                            check(!com.winlator.cmod.core.WineRuntimeGuard.isInUse(context, target.id)) { "This runtime is used by a container" }
                            com.winlator.cmod.core.ProtonPackageManager.deletePackage(context, target.id)
                            check(!target.file.exists()) { "Could not remove the runtime" }
                        }
                        "driver" -> {
                            com.winlator.cmod.contents.AdrenotoolsManager(context).removeDriver(target.id)
                            check(!target.file.exists()) { "Could not remove the driver" }
                        }
                        "bundled-gl" -> check(com.winlator.cmod.core.FileUtils.delete(target.file)) { "Could not remove the component" }
                        "backup", "log" -> check(target.file.delete()) { "Could not remove the save backup" }
                        "steam-partial" -> check(StoresBridge.removeStorageEntry(context, target.source, target.id, target.file.name)) { "Stores module is not installed" }
                    }
                } finally { ContainerSessionGate.maintained() }
            }
        }
        cached = null
    }
}
