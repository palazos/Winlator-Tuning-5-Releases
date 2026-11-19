package com.winlator.cmod.modules.runtime

import android.content.Context
import android.util.Log
import com.winlator.cmod.modules.ModuleStore
import dalvik.system.DexClassLoader
import java.io.File

/**
 * Loads an installed module classpath (dex or jar-with-dex+resources).
 * Native libs stay under lib/arm64-v8a and are System.load()'d by the plugin.
 */
object ModuleDexLoader {
    private const val TAG = "TuningModules"
    private val loaders = HashMap<String, ClassLoader>()

    fun optimizedDir(context: Context, moduleId: String): File =
        File(context.applicationContext.codeCacheDir, "tuning-dex/$moduleId")

    @Synchronized
    fun classLoader(context: Context, moduleId: String): ClassLoader? {
        loaders[moduleId]?.let { return it }
        val app = context.applicationContext
        val dir = ModuleStore.moduleDir(app, moduleId)
        val classpath = classpathEntries(app, moduleId, dir)
        if (classpath.isEmpty()) {
            Log.w(TAG, "No classpath entries for module $moduleId")
            return null
        }
        val optimized = optimizedDir(app, moduleId).also { it.mkdirs() }
        val native = File(dir, "lib/arm64-v8a")
        return try {
            DexClassLoader(
                classpath.joinToString(File.pathSeparator),
                optimized.absolutePath,
                native.takeIf { it.isDirectory }?.absolutePath,
                app.classLoader
            ).also { loaders[moduleId] = it }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load classpath for $moduleId: ${e.message}")
            null
        }
    }

    private fun classpathEntries(context: Context, moduleId: String, dir: File): List<String> {
        val manifest = ModuleStore.readManifest(context, moduleId)
        val declared = manifest?.dex.orEmpty()
        val files = if (declared.isNotEmpty()) {
            declared.map { File(dir, it) }
        } else {
            listOf(File(dir, "runtime.jar"), File(dir, "classes.dex"))
        }
        return files.filter { it.isFile }.map { it.absolutePath }.also {
            if (it.isEmpty()) Log.w(TAG, "Missing dex/jar for $moduleId in $dir")
        }
    }

    @Synchronized
    fun drop(context: Context, moduleId: String) {
        loaders.remove(moduleId)
        deleteRecursively(optimizedDir(context, moduleId))
        val parent = File(context.applicationContext.codeCacheDir, "tuning-dex")
        if (parent.isDirectory && parent.list().isNullOrEmpty()) {
            parent.delete()
        }
    }

    @Synchronized
    fun dropAll(context: Context) {
        val ids = loaders.keys.toList()
        loaders.clear()
        ids.forEach { drop(context, it) }
        deleteRecursively(File(context.applicationContext.codeCacheDir, "tuning-dex"))
    }

    fun loadClass(context: Context, moduleId: String, className: String): Class<*>? {
        val loader = classLoader(context, moduleId) ?: return null
        return runCatching { loader.loadClass(className) }.onFailure {
            Log.w(TAG, "Class $className missing in $moduleId: ${it.message}")
        }.getOrNull()
    }

    private fun deleteRecursively(file: File) {
        if (!file.exists()) return
        if (file.isDirectory) file.listFiles()?.forEach { deleteRecursively(it) }
        file.delete()
    }
}
