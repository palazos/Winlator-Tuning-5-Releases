package com.winlator.cmod.modules

import android.content.Context
import org.json.JSONObject
import java.io.File

object ModuleStore {
    private const val ROOT = "tuning-modules"

    fun rootDir(context: Context): File =
        File(context.applicationContext.filesDir, ROOT)

    fun ensureRoot(context: Context): File =
        rootDir(context).also { it.mkdirs() }

    fun moduleDir(context: Context, moduleId: String): File =
        File(ensureRoot(context), moduleId)

    fun manifestFile(context: Context, moduleId: String): File =
        File(moduleDir(context, moduleId), "module.json")

    fun isInstalled(context: Context, moduleId: String): Boolean {
        val manifest = manifestFile(context, moduleId)
        if (!manifest.isFile) return false
        return runCatching { ModuleManifest.parse(JSONObject(manifest.readText())) }.isSuccess
    }

    fun readManifest(context: Context, moduleId: String): ModuleManifest? {
        val manifest = manifestFile(context, moduleId)
        if (!manifest.isFile) return null
        return runCatching { ModuleManifest.parse(JSONObject(manifest.readText())) }.getOrNull()
    }

    fun nativeLibFile(context: Context, moduleId: String, libName: String): File? {
        val file = File(moduleDir(context, moduleId), "lib/arm64-v8a/$libName")
        return file.takeIf { it.isFile }
    }

    fun deleteModule(context: Context, moduleId: String): Boolean {
        // Do not call moduleDir(): that ensures the root and would recreate an empty tree.
        val dir = File(rootDir(context), moduleId)
        if (!dir.exists()) {
            pruneRootIfEmpty(context)
            return true
        }
        // Walk deepest-first so a mapped .so does not leave a half-deleted tree.
        val removed = deleteRecursivelyForced(dir)
        pruneRootIfEmpty(context)
        return removed && !dir.exists()
    }

    private fun pruneRootIfEmpty(context: Context) {
        val root = rootDir(context)
        if (!root.isDirectory) return
        val leftovers = root.listFiles()?.filter { it.isDirectory && !it.list().isNullOrEmpty() }
        if (leftovers.isNullOrEmpty()) root.deleteRecursively()
    }

    private fun deleteRecursivelyForced(file: File): Boolean {
        if (file.isDirectory) {
            file.listFiles()?.forEach { deleteRecursivelyForced(it) }
        }
        if (!file.exists()) return true
        if (file.delete()) return true
        // Last resort on some devices when the file was recently mapped.
        val tombstone = File(file.parentFile, ".trash-${file.name}-${System.nanoTime()}")
        if (file.renameTo(tombstone)) return tombstone.delete() || !tombstone.exists()
        return false
    }

    fun installedIds(context: Context): Set<String> {
        val root = rootDir(context)
        if (!root.isDirectory) return emptySet()
        return root.listFiles()
            ?.filter { it.isDirectory && isInstalled(context, it.name) }
            ?.map { it.name }
            ?.toSet()
            .orEmpty()
    }

    fun installedSizeBytes(context: Context, moduleId: String): Long {
        val dir = File(rootDir(context), moduleId)
        if (!dir.isDirectory) return 0L
        return dir.walkTopDown().filter { it.isFile }.map { it.length() }.sum()
    }
}
