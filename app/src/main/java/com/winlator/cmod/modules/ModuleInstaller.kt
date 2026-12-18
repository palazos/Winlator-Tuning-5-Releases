package com.winlator.cmod.modules

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

sealed class ModuleInstallResult {
    data class Ok(val manifest: ModuleManifest) : ModuleInstallResult()
    data class Err(val message: String) : ModuleInstallResult()
}

object ModuleInstaller {
    private const val TAG = "TuningModules"

    /**
     * Install a zip shipped in the APK when it is newer than the copy on disk.
     * Missing assets are ignored, so release builds that do not ship one stay unchanged.
     */
    @JvmStatic
    fun installBundledIfNewer(context: Context, moduleId: String, assetPath: String) {
        val app = context.applicationContext
        val zip = File(app.cacheDir, "bundled-$moduleId.zip")
        val copied = runCatching {
            app.assets.open(assetPath).use { input ->
                FileOutputStream(zip).use { output -> input.copyTo(output) }
            }
            zip.isFile && zip.length() > 0
        }.getOrDefault(false)
        if (!copied) return
        try {
            val packaged = manifestFromZip(zip) ?: return
            if (packaged.moduleId != moduleId) return
            val existing = ModuleStore.readManifest(app, moduleId)
            if (existing != null && !isNewerVersion(packaged.version, existing.version)) return
            if (productVersionError(app, packaged) != null) return
            if (existing != null) releaseRuntime(app, moduleId)
            val result = installFromZip(app, moduleId, zip)
            if (result is ModuleInstallResult.Err) Log.w(TAG, result.message)
        } finally {
            zip.delete()
        }
    }

    fun install(context: Context, moduleId: String, replace: Boolean = false): ModuleInstallResult {
        val app = context.applicationContext
        val entry = ModuleCatalog.find(moduleId)
            ?: ModuleCatalog.load().find { it.moduleId == moduleId }
            ?: return ModuleInstallResult.Err("Unknown module: $moduleId")

        if (!replace && ModuleStore.isInstalled(app, moduleId)) {
            val existing = ModuleStore.readManifest(app, moduleId)
            if (existing != null) return ModuleInstallResult.Ok(existing)
        }
        if (replace && moduleId == ModuleIds.VPN &&
            com.winlator.cmod.modules.runtime.VpnBridge.hasActiveRoom()
        ) {
            return ModuleInstallResult.Err("Leave the VPN room before updating this module.")
        }
        if (replace && moduleId == ModuleIds.STORES &&
            com.winlator.cmod.modules.runtime.StoresBridge.isBusy()
        ) {
            return ModuleInstallResult.Err("Finish store downloads and close Steam games before updating this module.")
        }
        val missing = ModuleDependencies.missing(app, moduleId, entry.requires)
        if (missing.isNotEmpty()) {
            val names = missing.joinToString { ModuleDependencies.displayName(app, it) }
            return ModuleInstallResult.Err("Install $names before this module.")
        }

        val zip = File(app.cacheDir, "tuning-module-$moduleId.zip")
        try {
            if (!downloadRelease(entry, zip) || !zip.isFile) {
                return ModuleInstallResult.Err("Could not download the module package.")
            }
            val packaged = manifestFromZip(zip)
                ?: return ModuleInstallResult.Err("Package is missing module.json.")
            val tooNew = productVersionError(app, packaged)
            if (tooNew != null) return ModuleInstallResult.Err(tooNew)
            if (replace) releaseRuntime(app, moduleId)
            return installFromZip(app, moduleId, zip)
        } finally {
            zip.delete()
        }
    }

    fun uninstall(context: Context, moduleId: String): ModuleInstallResult =
        uninstall(context.applicationContext, moduleId, mutableSetOf())

    private fun uninstall(app: Context, moduleId: String, removing: MutableSet<String>): ModuleInstallResult {
        if (!removing.add(moduleId)) {
            return removedManifest(moduleId)
        }
        if (moduleId == ModuleIds.VPN && com.winlator.cmod.modules.runtime.VpnBridge.hasActiveRoom()) {
            return ModuleInstallResult.Err("Leave the VPN room before uninstalling this module.")
        }

        if (moduleId == ModuleIds.STORES && com.winlator.cmod.modules.runtime.StoresBridge.isBusy()) {
            return ModuleInstallResult.Err("Finish store downloads and close Steam games before uninstalling this module.")
        }
        // Modules that require this one cannot stay installed without it.
        for (dependent in ModuleDependencies.dependents(app, moduleId)) {
            val result = uninstall(app, dependent, removing)
            if (result is ModuleInstallResult.Err) return result
        }

        // Tear down runtime first so files are not held open (mapped .so / dex).
        releaseRuntime(app, moduleId)

        // Drop download cache and any leftover zip for this module.
        app.cacheDir.listFiles()
            ?.filter { it.name.startsWith("tuning-module-$moduleId") }
            ?.forEach { it.deleteRecursively() }
        File(app.cacheDir, "tuning-module-$moduleId.zip").delete()

        if (!ModuleStore.deleteModule(app, moduleId)) {
            return ModuleInstallResult.Err("Could not remove the module files.")
        }

        // Final sweep: dex oat cache and empty module roots.
        com.winlator.cmod.modules.runtime.ModuleDexLoader.drop(app, moduleId)
        ModuleRegistry.refresh(app)
        if (moduleId in ModuleIds.FRAME_GEN_IDS) {
            FgEngineRegistry.refreshNative(app)
        }
        return removedManifest(moduleId)
    }

    private fun removedManifest(moduleId: String): ModuleInstallResult.Ok =
        ModuleInstallResult.Ok(
            ModuleManifest(
                moduleId = moduleId,
                version = "",
                minProductVersion = 0,
                displayName = ModuleCatalog.find(moduleId)?.displayName ?: moduleId,
                description = "",
                engineSlot = null,
                requires = emptyList(),
                conflicts = emptyList(),
                provides = emptyList(),
                uiContributions = emptyList(),
                dex = emptyList(),
                nativeLibs = emptyList()
            )
        )

    private fun releaseRuntime(app: Context, moduleId: String) {
        if (moduleId == ModuleIds.VPN) {
            com.winlator.cmod.modules.runtime.VpnBridge.purge(app)
        } else if (moduleId == ModuleIds.TOUCHSIM) {
            com.winlator.cmod.modules.runtime.TouchSimBridge.noteUnloaded()
        } else if (moduleId == ModuleIds.CONTROLLER_IMPROVES) {
            com.winlator.cmod.modules.runtime.ControllerImprovesBridge.noteUnloaded()
        } else if (moduleId == ModuleIds.STORES) {
            com.winlator.cmod.modules.runtime.StoresBridge.purge(app)
        } else if (moduleId == ModuleIds.STEAMPATCHES) {
            com.winlator.cmod.modules.runtime.SteamPatchesBridge.noteUnloaded()
        } else if (moduleId == ModuleIds.DIRECTAUDIO) {
            com.winlator.cmod.modules.runtime.DirectAudioBridge.noteUnloaded()
        } else if (moduleId == ModuleIds.GYRO) {
            com.winlator.cmod.modules.runtime.GyroBridge.noteUnloaded()
        } else {
            com.winlator.cmod.modules.runtime.ModuleDexLoader.drop(app, moduleId)
        }
        if (moduleId in ModuleIds.FRAME_GEN_IDS) {
            com.winlator.cmod.modules.runtime.FgNativeBridge.unload()
            com.winlator.cmod.modules.runtime.FgNativeBridge.purgeWorkDirs(app, moduleId)
        }
    }

    private fun installFromZip(context: Context, moduleId: String, zip: File): ModuleInstallResult {
        val target = ModuleStore.moduleDir(context, moduleId)
        if (target.exists()) target.deleteRecursively()
        target.mkdirs()

        ZipInputStream(BufferedInputStream(zip.inputStream())).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                val out = File(target, entry.name)
                if (entry.isDirectory) {
                    out.mkdirs()
                } else {
                    out.parentFile?.mkdirs()
                    FileOutputStream(out).use { fos -> zis.copyTo(fos) }
                }
                zis.closeEntry()
            }
        }

        val manifestFile = ModuleStore.manifestFile(context, moduleId)
        if (!manifestFile.isFile) {
            target.deleteRecursively()
            return ModuleInstallResult.Err("Package is missing module.json.")
        }
        val manifest = runCatching {
            ModuleManifest.parse(JSONObject(manifestFile.readText()))
        }.getOrElse {
            target.deleteRecursively()
            return ModuleInstallResult.Err("Invalid module.json: ${it.message}")
        }
        if (manifest.moduleId != moduleId) {
            target.deleteRecursively()
            return ModuleInstallResult.Err("Module id mismatch (${manifest.moduleId}).")
        }
        val tooNew = productVersionError(context, manifest)
        if (tooNew != null) {
            target.deleteRecursively()
            return ModuleInstallResult.Err(tooNew)
        }
        val missing = ModuleDependencies.missing(context, moduleId, manifest.requires)
        if (missing.isNotEmpty()) {
            target.deleteRecursively()
            val names = missing.joinToString { ModuleDependencies.displayName(context, it) }
            return ModuleInstallResult.Err("Install $names before this module.")
        }
        for (lib in manifest.nativeLibs) {
            if (ModuleStore.nativeLibFile(context, moduleId, lib) == null) {
                target.deleteRecursively()
                return ModuleInstallResult.Err("Package is missing native library: $lib")
            }
        }
        for (entry in manifest.dex) {
            val dexFile = File(target, entry)
            if (!dexFile.isFile) {
                target.deleteRecursively()
                return ModuleInstallResult.Err("Package is missing classpath entry: $entry")
            }
        }
        // Drop any previous in-process ClassLoader so the new jar/dex is picked up.
        com.winlator.cmod.modules.runtime.ModuleDexLoader.drop(context, moduleId)
        if (moduleId == ModuleIds.VPN) {
            com.winlator.cmod.modules.runtime.VpnBridge.noteUnloaded()
        }
        if (moduleId == ModuleIds.STORES) {
            com.winlator.cmod.modules.runtime.StoresBridge.noteUnloaded()
        }
        ModuleRegistry.refresh(context)
        if (moduleId in ModuleIds.FRAME_GEN_IDS) {
            FgEngineRegistry.refreshNative(context)
        }
        Log.i(TAG, "Installed module $moduleId ${manifest.version}")
        return ModuleInstallResult.Ok(manifest)
    }

    private fun manifestFromZip(zip: File): ModuleManifest? {
        return runCatching {
            ZipFile(zip).use { archive ->
                val entry = archive.getEntry("module.json") ?: return null
                val text = archive.getInputStream(entry).bufferedReader().use { it.readText() }
                ModuleManifest.parse(JSONObject(text))
            }
        }.getOrNull()
    }

    private fun isNewerVersion(candidate: String, installed: String): Boolean {
        val left = candidate.split('.')
        val right = installed.split('.')
        val count = maxOf(left.size, right.size)
        for (i in 0 until count) {
            val diff = (left.getOrNull(i)?.toIntOrNull() ?: 0) - (right.getOrNull(i)?.toIntOrNull() ?: 0)
            if (diff != 0) return diff > 0
        }
        return false
    }

    /** Refuse a package that needs a newer app than the one running. */
    private fun productVersionError(context: Context, manifest: ModuleManifest): String? {
        val required = manifest.minProductVersion
        if (required <= 0) return null
        val installed = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
        if (required <= installed) return null
        return "This module needs app version $required. This app is version $installed."
    }

    private fun downloadRelease(entry: CatalogEntry, dest: File): Boolean {
        // Use the public latest/download URL — no GitHub API (avoids 403 rate limits).
        return runCatching {
            downloadFile(ModuleCatalog.latestDownloadUrl(entry), dest)
        }.onFailure { Log.w(TAG, "Download failed: ${it.message}") }.getOrDefault(false)
    }

    private fun downloadFile(url: String, dest: File): Boolean {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 120_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "WinlatorTuning-Modules")
        }
        if (conn.responseCode !in 200..299) return false
        dest.parentFile?.mkdirs()
        conn.inputStream.use { input ->
            FileOutputStream(dest).use { output -> input.copyTo(output) }
        }
        return dest.isFile && dest.length() > 0
    }

}
