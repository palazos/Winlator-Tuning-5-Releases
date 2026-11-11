package com.winlator.cmod.steam.library

import android.content.Context
import com.winlator.cmod.container.Container
import com.winlator.cmod.container.ContainerManager
import com.winlator.cmod.container.Shortcut
import com.winlator.cmod.contents.ContentsManager
import com.winlator.cmod.core.Callback
import com.winlator.cmod.core.FileUtils
import com.winlator.cmod.core.ProtonPackageManager
import com.winlator.cmod.core.WineUtils
import com.winlator.cmod.steam.core.SteamStore
import com.winlator.cmod.xenvironment.ImageFs
import java.io.File

// A Steam shortcut can leave the original container for another Proton. The
// original stays on Proton 11.0-1 and stays SteamStore.containerId, because
// alignProton rebuilds whichever container that id points at.
object SteamProton {
    const val ORIGINAL_ID = "proton-11.0-1-arm64ec"
    private const val CLONE_EXTRA = "steamProtonClone"

    class Choice(val id: String, val title: String, val origin: String)

    private val choices = listOf(
        Choice("proton-9.0-arm64ec", "Proton 9 arm64ec", "Tuning"),
        Choice("proton-9.0-x86_64", "Proton 9 x86_64", "Tuning"),
        Choice("proton-10.0-5-arm64ec", "Proton 10.0-5 arm64ec", "Tuning"),
        Choice("proton-10.0-5-x86_64", "Proton 10.0-5 x86_64", "Tuning"),
        Choice(ORIGINAL_ID, "Proton 11.0-1 arm64ec", "Tuning"),
        Choice("proton-11.0-2-arm64ec", "Proton 11.0-2 arm64ec", "GameNative"),
        Choice("proton-11.0-2-x86_64", "Proton 11.0-2 x86_64", "Bannerlator"),
        Choice("proton-11.0-12.3-arm64ec", "DroidDeck-Proton 11.0-12.3 arm64ec", "Bannerlator"),
        Choice("proton-11.0-12.3-x86_64", "DroidDeck-Proton 11.0-12.3 x86_64", "Bannerlator")
    )

    @JvmStatic
    fun applies(context: Context, shortcut: Shortcut): Boolean {
        if (shortcut.getExtra("steamAppId", "").isEmpty()) return false
        val container = shortcut.container
        if (container.getExtra(CLONE_EXTRA, "").isNotEmpty()) return true
        val originalId = SteamStore.containerId(context)
        if (originalId >= 0 && container.id == originalId) return true
        return originalId < 0 && container.name == "Steam"
    }

    @JvmStatic
    fun choices(): List<Choice> = choices

    @JvmStatic
    fun label(context: Context, choice: Choice): String {
        val state = if (ProtonPackageManager.isInstalled(context, choice.id)) "Installed" else "Download"
        return choice.title + " · " + choice.origin + " · " + state
    }

    // Copies the prefix so user.reg and system.reg stay. Replacing only the
    // wine version string would leave the previous Proton's system DLLs.
    @JvmStatic
    fun assign(context: Context, shortcut: Shortcut, protonId: String, onStatus: Callback<String>?): Boolean {
        if (choices.none { it.id == protonId }) return false
        if (shortcut.container.wineVersion == protonId) return true
        val choice = choices.first { it.id == protonId }
        if (!ensureInstalled(context, choice, onStatus)) return false
        val manager = ContainerManager(context)
        val target = if (protonId == ORIGINAL_ID) {
            originalContainer(context, manager) ?: return false
        } else {
            manager.containers.firstOrNull { it.getExtra(CLONE_EXTRA, "") == protonId }
                ?: createClone(context, shortcut.container, choice, onStatus)
                ?: return false
        }
        if (target.id == shortcut.container.id) return true
        onStatus?.call("Moving the shortcut…")
        if (!shortcut.cloneToContainer(target)) return false
        shortcut.file.delete()
        File(shortcut.file.path.removeSuffix(".desktop") + ".lnk").delete()
        return true
    }

    private fun ensureInstalled(context: Context, choice: Choice, onStatus: Callback<String>?): Boolean {
        if (ProtonPackageManager.isInstalled(context, choice.id)) return true
        val info = ProtonPackageManager.getPackage(choice.id) ?: return false
        val archive = File(context.cacheDir, info.fileName)
        onStatus?.call("Downloading " + choice.title + "…")
        var lastBucket = -1
        val downloaded = ProtonPackageManager.downloadPackage(info, archive) { progress ->
            val bucket = progress / 5 * 5
            if (bucket != lastBucket) {
                lastBucket = bucket
                onStatus?.call("Downloading " + choice.title + "… " + bucket + "%")
            }
        }
        if (!downloaded) return false
        onStatus?.call("Installing " + choice.title + "…")
        val installed = ProtonPackageManager.installPackage(context, choice.id, archive)
        archive.delete()
        return installed
    }

    private fun originalContainer(context: Context, manager: ContainerManager): Container? {
        val saved = SteamStore.containerId(context)
        if (saved >= 0) {
            val byId = manager.getContainerById(saved)
            if (byId != null) return byId
        }
        return manager.containers.firstOrNull {
            it.name == "Steam" && it.getExtra(CLONE_EXTRA, "").isEmpty()
        }
    }

    private fun createClone(
        context: Context,
        source: Container,
        choice: Choice,
        onStatus: Callback<String>?
    ): Container? {
        val home = File(ImageFs.find(context).rootDir, "home")
        val id = nextContainerId(home)
        val dest = File(home, ImageFs.USER + "-" + id)
        if (!dest.mkdirs()) return null
        onStatus?.call("Copying the Steam prefix…")
        val copied = FileUtils.copy(source.rootDir, dest, Callback { file ->
            FileUtils.chmod(file, Integer.parseInt("771", 8))
        })
        if (!copied || !File(dest, ".wine/user.reg").isFile) {
            FileUtils.delete(dest)
            return null
        }
        clearShortcuts(File(dest, ".wine/drive_c/users/" + ImageFs.USER + "/Desktop"))
        val container = ContainerManager(context).getContainerById(id) ?: run {
            FileUtils.delete(dest)
            return null
        }
        container.name = "Steam · " + choice.title
        container.wineVersion = choice.id
        container.putExtra(CLONE_EXTRA, choice.id)
        container.saveData()
        onStatus?.call("Preparing " + choice.title + "…")
        // A prefix made by a newer Proton does not start on an older one.
        FileUtils.delete(File(dest, ".wine"))
        if (extractFreshPrefix(context, container, choice.id)) {
            File(dest, ".steam-proton").writeText(choice.id)
        } else if (!FileUtils.copy(File(source.rootDir, ".wine"), File(dest, ".wine"), null) ||
            !overlaySystemDlls(context, container, choice.id)
        ) {
            FileUtils.delete(dest)
            return null
        }
        clearShortcuts(File(dest, ".wine/drive_c/users/" + ImageFs.USER + "/Desktop"))
        WineUtils.createDosdevicesSymlinks(container)
        return container
    }

    // Old clones copied the Proton 11 prefix. Replace it once with this Proton's own prefix.
    @JvmStatic
    fun ensurePrefix(context: Context, shortcut: Shortcut, onStatus: Callback<String>?): Boolean {
        val container = shortcut.container
        val protonId = container.getExtra(CLONE_EXTRA, "")
        if (protonId.isEmpty()) return true
        val marker = File(container.rootDir, ".steam-proton")
        if (marker.isFile && marker.readText().trim() == protonId) return true
        if (!ProtonPackageManager.isInstalled(context, protonId)) return false
        val savedShortcut = if (shortcut.file.isFile) shortcut.file.readBytes() else ByteArray(0)
        onStatus?.call("Preparing this Proton…")
        val wine = File(container.rootDir, ".wine")
        val backup = File(context.cacheDir, "steam-wine-" + container.id)
        FileUtils.delete(backup)
        if (wine.isDirectory && !FileUtils.copy(wine, backup, null)) return false
        FileUtils.delete(wine)
        container.wineVersion = protonId
        container.saveData()
        val extracted = extractFreshPrefix(context, container, protonId)
        if (!extracted) {
            if (backup.isDirectory) FileUtils.copy(backup, wine, null)
            FileUtils.delete(backup)
            return false
        }
        FileUtils.delete(backup)
        if (savedShortcut.isNotEmpty()) {
            val desktop = File(wine, "drive_c/users/" + ImageFs.USER + "/Desktop")
            desktop.mkdirs()
            File(desktop, shortcut.file.name).writeBytes(savedShortcut)
        }
        WineUtils.createDosdevicesSymlinks(container)
        marker.writeText(protonId)
        return true
    }

    private fun extractFreshPrefix(context: Context, container: Container, protonId: String): Boolean {
        val contents = ContentsManager(context)
        contents.syncContents()
        return ContainerManager(context).extractContainerPatternFile(
            container, protonId, contents, container.rootDir, null
        )
    }

    private fun nextContainerId(home: File): Int {
        var id = 1
        val prefix = ImageFs.USER + "-"
        for (file in home.listFiles().orEmpty()) {
            if (!file.isDirectory || !file.name.startsWith(prefix)) continue
            val number = file.name.removePrefix(prefix).toIntOrNull() ?: continue
            if (number >= id) id = number + 1
        }
        while (File(home, prefix + id).exists()) id++
        return id
    }

    private fun clearShortcuts(desktop: File) {
        for (file in desktop.listFiles().orEmpty()) {
            if (file.name.endsWith(".desktop") || file.name.endsWith(".lnk")) file.delete()
        }
    }

    // FileUtils.copy drops symlinks, so the drive letters are created again
    // from the container's drive list after the registry has been copied.
    private fun overlaySystemDlls(context: Context, container: Container, protonId: String): Boolean {
        val wineLib = File(ProtonPackageManager.getInstallDir(context, protonId), "lib/wine")
        val windows = File(container.rootDir, ".wine/drive_c/windows")
        val arm64ec = protonId.endsWith("arm64ec")
        val systemSrc = File(wineLib, if (arm64ec) "aarch64-windows" else "x86_64-windows")
        val wowSrc = File(wineLib, "i386-windows")
        if (!systemSrc.isDirectory || !wowSrc.isDirectory) return false
        File(windows, "system32/icu.dll").delete()
        File(windows, "syswow64/icu.dll").delete()
        if (!copyDlls(systemSrc, File(windows, "system32"), wineLib, arm64ec)) return false
        return copyDlls(wowSrc, File(windows, "syswow64"), wineLib, false)
    }

    private fun copyDlls(src: File, dst: File, wineLib: File, arm64ecSystem32: Boolean): Boolean {
        if (!dst.isDirectory && !dst.mkdirs()) return false
        val files = src.listFiles() ?: return false
        for (file in files) {
            if (!file.isFile) continue
            if (file.name == "tabtip.exe" || file.name == "icu.dll") continue
            var from = file
            if (arm64ecSystem32 && file.name == "iexplore.exe") {
                val replacement = File(wineLib, "i386-windows/iexplore.exe")
                if (replacement.isFile) from = replacement
            }
            if (!FileUtils.copy(from, File(dst, file.name))) return false
        }
        return true
    }
}
