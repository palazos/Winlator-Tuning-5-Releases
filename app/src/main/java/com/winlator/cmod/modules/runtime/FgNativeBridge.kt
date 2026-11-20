package com.winlator.cmod.modules.runtime

import android.content.Context
import android.util.Log
import com.winlator.cmod.modules.ModuleIds
import com.winlator.cmod.modules.ModuleStore
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * Loads Frame Gen native plugins from installed Tuning Modules.
 *
 * Tuning ships two plugins (Java X11 vs X++ layouts). Load only the matching
 * host renderer before [dlopen], and never preload both — that made the probe
 * always pick X++.
 */
object FgNativeBridge {
    private const val TAG = "TuningModules"

    /** Unknown presenter: native probes already-loaded libs; Tuning may be deferred. */
    const val PREFER_XPP_AUTO = -1
    const val PREFER_XPP_NO = 0
    const val PREFER_XPP_YES = 1

    @Volatile private var loaded = false
    @Volatile private var loaderReady = false
    @Volatile private var lastPreferXpp: Int = PREFER_XPP_AUTO

    @JvmStatic
    fun ensureLoader(): Boolean {
        if (loaderReady) return true
        return try {
            System.loadLibrary("fg_loader")
            loaderReady = true
            true
        } catch (t: Throwable) {
            Log.w(TAG, "fg_loader unavailable: ${t.message}")
            false
        }
    }

    /** Load only the host the Tuning plugin will DT_NEEDED. */
    @JvmStatic
    fun ensureHostForTuning(preferXpp: Int) {
        ensureLoader()
        if (preferXpp == PREFER_XPP_YES) {
            tryLoad("ludashix11")
        } else if (preferXpp == PREFER_XPP_NO) {
            tryLoad("vulkan_renderer")
        } else {
            // Auto: do not force either; LSFG/WFG do not need a presenter host.
        }
    }

    private fun tryLoad(name: String) {
        try {
            System.loadLibrary(name)
        } catch (t: Throwable) {
            Log.w(TAG, "Optional loadLibrary($name): ${t.message}")
        }
    }

    /**
     * @param preferXpp [PREFER_XPP_YES] for NativeX11/X++, [PREFER_XPP_NO] for
     *   Java Vulkan X11, [PREFER_XPP_AUTO] when the presenter is not known yet
     *   (MainActivity / install). Auto skips Tuning until a host is already mapped.
     */
    @JvmStatic
    @JvmOverloads
    fun reload(context: Context, preferXpp: Int = PREFER_XPP_AUTO) {
        if (!ensureLoader()) return
        lastPreferXpp = preferXpp
        val app = context.applicationContext
        try {
            nativeUnloadAll()
        } catch (t: Throwable) {
            Log.w(TAG, "nativeUnloadAll: ${t.message}")
        }
        loaded = false
        var any = false
        for (id in ModuleIds.FRAME_GEN_IDS) {
            if (!ModuleStore.isInstalled(app, id)) continue
            val libDir = File(ModuleStore.moduleDir(app, id), "lib/arm64-v8a")
            if (!libDir.isDirectory) {
                Log.w(TAG, "FG module $id missing lib dir")
                continue
            }
            if (id == ModuleIds.FG_TUNING) {
                if (preferXpp == PREFER_XPP_AUTO) {
                    // Wait until game start names the presenter; loading both hosts
                    // earlier forced the X++ plugin on Java X11 sessions.
                    Log.i(TAG, "Defer Tuning FG until presenter is known")
                    continue
                }
                ensureHostForTuning(preferXpp)
            }
            val workDir = prepareWorkDir(app, id, libDir) ?: continue
            val xppFlag = if (id == ModuleIds.FG_TUNING) preferXpp else PREFER_XPP_AUTO
            if (nativeLoadModule(id, workDir.absolutePath, xppFlag)) {
                any = true
                Log.i(TAG, "Loaded FG module $id from ${workDir.absolutePath} (preferXpp=$xppFlag)")
            } else {
                Log.w(TAG, "Failed to load FG module $id from ${workDir.absolutePath}")
            }
        }
        loaded = any
        Log.i(TAG, "FG native reload done, loaded=$loaded tuning=${nativeHasEngine(ModuleIds.FG_TUNING)}")
    }

    private fun prepareWorkDir(context: Context, moduleId: String, srcDir: File): File? {
        val work = File(context.codeCacheDir, "fg-native/$moduleId-${System.nanoTime()}")
        if (!work.mkdirs()) {
            Log.w(TAG, "Cannot create FG work dir $work")
            return null
        }
        val files = srcDir.listFiles() ?: return null
        for (src in files) {
            if (!src.isFile || !src.name.endsWith(".so")) continue
            val dst = File(work, src.name)
            try {
                FileInputStream(src).use { input ->
                    FileOutputStream(dst).use { output -> input.copyTo(output) }
                }
                dst.setReadable(true, true)
                dst.setExecutable(true, true)
            } catch (t: Throwable) {
                Log.w(TAG, "Copy ${src.name} failed: ${t.message}")
                work.deleteRecursively()
                return null
            }
        }
        val root = File(context.codeCacheDir, "fg-native")
        root.listFiles()?.forEach { old ->
            if (old.isDirectory && old.name.startsWith("$moduleId-") && old != work) {
                old.deleteRecursively()
            }
        }
        return work
    }

    @JvmStatic
    fun unload() {
        if (!loaderReady) return
        try {
            nativeUnloadAll()
        } catch (_: Throwable) {
        }
        loaded = false
    }

    /** Drop unique .so copies under code_cache/fg-native after uninstall. */
    @JvmStatic
    fun purgeWorkDirs(context: Context, moduleId: String) {
        val root = File(context.applicationContext.codeCacheDir, "fg-native")
        if (!root.isDirectory) return
        root.listFiles()?.forEach { old ->
            if (old.isDirectory && old.name.startsWith("$moduleId-")) {
                old.deleteRecursively()
            }
        }
        if (root.listFiles().isNullOrEmpty()) root.delete()
    }

    @JvmStatic
    fun isLoaded(): Boolean = loaded

    @JvmStatic
    fun hasTuning(): Boolean = loaderReady && nativeHasEngine(ModuleIds.FG_TUNING)

    @JvmStatic
    external fun nativeLoadModule(moduleId: String, libDir: String, preferXpp: Int): Boolean

    @JvmStatic
    external fun nativeUnloadAll()

    @JvmStatic
    external fun nativeHasEngine(moduleId: String): Boolean
}
