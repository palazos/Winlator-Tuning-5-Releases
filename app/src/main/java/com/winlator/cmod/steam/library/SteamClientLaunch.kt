package com.winlator.cmod.steam.library

import android.content.Context
import android.util.Log
import com.winlator.cmod.container.Container
import com.winlator.cmod.contents.ContentsManager
import com.winlator.cmod.core.EnvVars
import com.winlator.cmod.core.FileUtils
import com.winlator.cmod.core.WineInfo
import com.winlator.cmod.steam.core.SteamFeature
import com.winlator.cmod.steam.core.SteamStore
import com.winlator.cmod.xenvironment.ImageFs
import java.io.File

// The game needs a signed-in Steam process, not the official client window.
// steamhost.exe loads steamclient.dll, signs in with the stored session, and starts the game.
object SteamClientLaunch {
    @JvmStatic
    fun clientDir(context: Context, container: Container): File? {
        if (!SteamFeature.ENABLED) return null
        val library = SteamStore.libraryDir(context) ?: return null
        if (!owns(context, container)) return null
        return SteamLibrary.prepareClient(context)
    }

    // steam_api returns "restart Steam" unless the game process itself was started
    // with this id. The launcher otherwise forces SteamGameId=0 for every guest.
    @JvmStatic
    fun applyGuestIdentity(envVars: EnvVars, appId: String) {
        val id = appId.filter { it.isDigit() }
        if (id.isEmpty()) return
        envVars.put("SteamAppId", id)
        envVars.put("SteamGameId", id)
    }

    @JvmStatic
    fun prepare(context: Context, container: Container, startCommand: String, appId: String): String {
        if (!SteamFeature.ENABLED) return startCommand
        val library = SteamStore.libraryDir(context) ?: return startCommand
        if (!owns(context, container)) return startCommand
        val home = SteamLibrary.steamHome(context)
        SteamLibrary.attachClientDrive(context, container)
        val clientLetter = driveLetter(container, home.absolutePath) ?: return startCommand
        val letter = driveLetter(container, library) ?: return startCommand
        // The installer stub ships a Steam.exe and no steamclient.dll. Starting
        // the host then only produces the sign-in dialog.
        val dll = File(SteamLibrary.prepareClient(context), "steamclient.dll")
        if (!dll.isFile) return startCommand
        // 64-bit games load steamclient64.dll and join this host. Proton would
        // send tier0_s64 and vstdlib_s64 to ntdll, which does not export them.
        allowNativeSteamClient64(context, container)
        val drive = File(container.rootDir, ".wine/drive_c")
        drive.mkdirs()
        if (!copyHost(context, drive)) return startCommand
        val id = appId.filter { it.isDigit() }
        id.toIntOrNull()?.let { SteamPatches.apply(library, it) }
        val files = if (gameFilesReady(startCommand)) "ok" else "bad"
        // steamclient reads this when the game process has no SteamAppId.
        // Without it GetAppID is 0 and the game reports that Steam is not running.
        writeAppId(startCommand, id)
        val gameDir = windowsGameDir(letter, library, startCommand)
        File(drive, "steam-host.txt").delete()
        FileUtils.writeString(
            File(drive, "shost.dat"),
            launchFile(context, clientLetter, letter, id, startCommand, files, gameDir),
        )
        return "C:\\steamhost.exe C:\\shost.dat"
    }

    // A shortcut made before the launch entry was stored may point at a server
    // tool. Steam starts Star Conflict from the install folder, not from win64.
    @JvmStatic
    fun repairLaunch(fullPath: String): Array<String>? {
        val cleaned = fullPath.replace("\"", "").trim()
        if (cleaned.isEmpty()) return null
        val exe = File(cleaned)
        var dir = exe.parentFile
        var root: File? = null
        var guard = 0
        while (dir != null && guard++ < 8) {
            if (File(dir, "win64/game.exe").isFile) {
                root = dir
                break
            }
            dir = dir.parentFile
        }
        val gameRoot = root ?: return null
        val client = File(gameRoot, "win64/game.exe")
        val path = cleaned.replace('\\', '/')
        val tool = path.contains("/cloud/") || path.contains("/mongodb/")
        val isClient = client.absolutePath == exe.absolutePath
        if (!tool && !isClient) return null
        return arrayOf(gameRoot.absolutePath, "win64/game.exe", "-launchLocalServer")
    }

    private fun owns(context: Context, container: Container): Boolean {
        val saved = SteamStore.containerId(context)
        return container.id == saved || (saved < 0 && container.name == "Steam")
    }

    private fun driveLetter(container: Container, library: String): String? {
        val want = library.trimEnd('/')
        for (drive in container.drivesIterator()) {
            val letter = drive[0]
            val path = drive[1].trimEnd('/')
            if (path == want) return letter
        }
        return null
    }

    // Same length, so the comparison in ntdll misses and Wine loads the real DLLs.
    private fun allowNativeSteamClient64(context: Context, container: Container) {
        val version = container.wineVersion
        if (version.isNullOrEmpty()) return
        val roots = linkedSetOf(File(ImageFs.find(context).rootDir, "opt/$version"))
        try {
            val path = WineInfo.fromIdentifier(context, ContentsManager(context), version).path
            if (!path.isNullOrEmpty()) roots.add(File(path))
        } catch (error: Exception) {
            Log.w("WinlatorSteam", "Could not resolve the Wine directory", error)
        }
        for (root in roots) {
            neutralizeSteamRedirect(File(root, "lib/wine/aarch64-windows/ntdll.dll"))
        }
    }

    private fun neutralizeSteamRedirect(ntdll: File) {
        if (!ntdll.isFile) return
        try {
            val bytes = ntdll.readBytes()
            var changed = false
            var data = bytes
            val pairs = arrayOf(
                "tier0_s64.dll" to "tier0_s64.d00",
                "vstdlib_s64.dll" to "vstdlib_s64.d00",
            )
            for ((from, to) in pairs) {
                val old = from.toByteArray(Charsets.US_ASCII)
                val replacement = to.toByteArray(Charsets.US_ASCII)
                val next = replaceBytes(data, old, replacement)
                if (next != null) {
                    data = next
                    changed = true
                }
            }
            if (changed) ntdll.writeBytes(data)
        } catch (error: Exception) {
            Log.w("WinlatorSteam", "Could not keep the 64-bit Steam libraries native", error)
        }
    }

    private fun replaceBytes(data: ByteArray, old: ByteArray, replacement: ByteArray): ByteArray? {
        if (old.size != replacement.size || old.isEmpty()) return null
        var index = indexOf(data, old, 0)
        if (index < 0) return null
        val out = data.copyOf()
        while (index >= 0) {
            replacement.copyInto(out, index)
            index = indexOf(out, old, index + old.size)
        }
        return out
    }

    private fun indexOf(data: ByteArray, needle: ByteArray, start: Int): Int {
        val last = data.size - needle.size
        var i = start
        while (i <= last) {
            var matches = true
            for (j in needle.indices) {
                if (data[i + j] != needle[j]) {
                    matches = false
                    break
                }
            }
            if (matches) return i
            i++
        }
        return -1
    }

    private fun copyHost(context: Context, drive: File): Boolean {
        return try {
            context.assets.open("steam/steamhost.exe").use { input ->
                File(drive, "steamhost.exe").outputStream().use { output -> input.copyTo(output) }
            }
            true
        } catch (error: Exception) {
            Log.w("WinlatorSteam", "Could not install steamhost.exe", error)
            false
        }
    }

    private fun launchFile(
        context: Context,
        clientLetter: String,
        letter: String,
        appId: String,
        startCommand: String,
        files: String,
        gameDir: String,
    ): String {
        val account = SteamStore.account(context).orEmpty()
        val token = SteamStore.refreshToken(context).orEmpty()
        val steamId = SteamStore.steamId(context) ?: "0"
        return "account=$account\r\n" +
            "token=$token\r\n" +
            "steamid=$steamId\r\n" +
            "appid=$appId\r\n" +
            "client=$clientLetter:\\.steam\\client\r\n" +
            "gamedir=$gameDir\r\n" +
            "files=$files\r\n" +
            "command=$startCommand\r\n"
    }

    private fun writeAppId(startCommand: String, appId: String) {
        if (appId.isEmpty()) return
        val dir = gameDirectory(startCommand) ?: return
        try {
            File(dir, "steam_appid.txt").writeText("$appId\n")
        } catch (error: Exception) {
            Log.w("WinlatorSteam", "Could not write steam_appid.txt", error)
        }
    }

    private fun windowsGameDir(letter: String, library: String, startCommand: String): String {
        val dir = gameDirectory(startCommand) ?: return ""
        val root = library.trimEnd('/')
        val full = dir.absolutePath.trimEnd('/')
        if (!full.startsWith(root)) return ""
        val relative = full.substring(root.length).trimStart('/').replace('/', '\\')
        return if (relative.isEmpty()) "$letter:\\" else "$letter:\\$relative"
    }

    // steam_api.dll is created at full size before its bytes arrive. A failed
    // write leaves a file that is not a DLL, and the game exits as soon as it loads.
    private fun gameFilesReady(startCommand: String): Boolean {
        val dir = gameDirectory(startCommand) ?: return true
        val apis = listOf(File(dir, "steam_api.dll"), File(dir, "steam_api64.dll")).filter { it.isFile }
        if (apis.isEmpty()) return true
        return apis.all { startsWithMz(it) }
    }

    private fun gameDirectory(startCommand: String): File? {
        val marker = "/dir "
        val at = startCommand.indexOf(marker)
        if (at < 0) return null
        val rest = startCommand.substring(at + marker.length).trim()
        val path = if (rest.startsWith("\"")) {
            val end = rest.indexOf('"', 1)
            if (end < 0) return null
            rest.substring(1, end)
        } else {
            val end = rest.indexOf(' ')
            if (end < 0) rest else rest.substring(0, end)
        }
        return if (path.isEmpty()) null else File(path)
    }

    private fun startsWithMz(file: File): Boolean {
        return try {
            file.inputStream().use { input ->
                val header = ByteArray(2)
                input.read(header) == 2 && header[0] == 'M'.code.toByte() && header[1] == 'Z'.code.toByte()
            }
        } catch (error: Exception) {
            false
        }
    }

}
