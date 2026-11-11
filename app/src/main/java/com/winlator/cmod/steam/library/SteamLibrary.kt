package com.winlator.cmod.steam.library

import android.content.Context
import android.util.Log
import com.winlator.cmod.container.Container
import com.winlator.cmod.container.ContainerManager
import com.winlator.cmod.container.Shortcut
import com.winlator.cmod.contents.ContentProfile
import com.winlator.cmod.contents.ContentsManager
import com.winlator.cmod.core.DefaultVersion
import com.winlator.cmod.core.FileUtils
import com.winlator.cmod.core.GPUInformation
import com.winlator.cmod.core.KeyValueSet
import com.winlator.cmod.core.ProtonPackageManager
import com.winlator.cmod.steam.core.SteamStore
import com.winlator.cmod.steam.session.SteamGame
import com.winlator.cmod.xenvironment.ImageFs
import `in`.dragonbra.javasteam.steam.steamclient.SteamClient
import `in`.dragonbra.javasteam.steam.steamclient.configuration.SteamConfiguration
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import android.os.Handler
import android.os.Looper

// The Steam container is created after login. It uses Proton 11 ARM64EC, not the
// bundled Proton 9: the current Steam client is a new Chromium build and Wine 9
// does not keep up with it. x86_64 Proton is the wrong build for this device.
// Startup stays normal so a later Steam client is not killed on boot.
object SteamLibrary {
    private const val TAG = "WinlatorSteam"
    private const val CONTAINER_NAME = "Steam"
    private const val PROTON_ID = "proton-11.0-1-arm64ec"
    private const val STEAM_SETUP_URL = "https://cdn.cloudflare.steamstatic.com/client/installer/SteamSetup.exe"
    // Shipped in assets/dxwrapper. VKD3D 2.x does not work with DXVK 1.x.
    private const val BUNDLED_VKD3D = "2.14.1"
    private const val VKD3D_DXVK = "2.3.1"
    // Shared storage drops chunks when two files are written at once.
    private const val SHARED_WRITERS = 1
    // A depot of many tiny files spends its time opening and closing them.
    private const val PRIVATE_WRITERS = 16
    // Default private download. The folder step can raise or lower these.
    // Maximum is 16 and 8: eight cores, and eight connections per Steam server.
    // This phone's Java heap is 512 MB, so the connections stop there.
    const val DOWNLOAD_THREADS = 8
    const val DECOMPRESS_THREADS = 4

    enum class DownloadEffort(val downloads: Int, val decompress: Int) {
        LIGHT(4, 2),
        NORMAL(DOWNLOAD_THREADS, DECOMPRESS_THREADS),
        HIGH(DOWNLOAD_THREADS, 8),
        MAXIMUM(16, 8);

        companion object {
            fun fromName(value: String?): DownloadEffort =
                entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: NORMAL
        }
    }

    fun privateLibrary(context: Context): File = File(context.filesDir, "steam-library")

    // The client and its package cache stay off the folder the user picked for games.
    // Shared storage makes Steam's own files slow to open.
    fun steamHome(context: Context): File = File(context.filesDir, "steam-home")

    fun prepareClient(context: Context): File {
        val client = File(steamHome(context), ".steam/client")
        client.mkdirs()
        return client
    }

    fun attachClientDrive(context: Context, container: Container) {
        val saved = SteamStore.containerId(context)
        val owns = container.id == saved || (saved < 0 && container.name == CONTAINER_NAME)
        if (!owns) return
        mountDrive(container, steamHome(context))
    }

    fun isPrivateLibrary(context: Context, library: String): Boolean {
        return library.trimEnd('/') == privateLibrary(context).absolutePath.trimEnd('/')
    }

    fun fileWriters(context: Context, library: String): Int {
        return if (isPrivateLibrary(context, library)) PRIVATE_WRITERS else SHARED_WRITERS
    }

    fun downloadEffort(context: Context): DownloadEffort =
        DownloadEffort.fromName(SteamStore.downloadEffort(context))

    // Shared storage is limited by one writer, so the effort choice stays on the private folder.
    fun downloadThreads(context: Context, library: String): Int =
        if (isPrivateLibrary(context, library)) downloadEffort(context).downloads else DOWNLOAD_THREADS

    fun decompressThreads(context: Context, library: String): Int =
        if (isPrivateLibrary(context, library)) downloadEffort(context).decompress else DECOMPRESS_THREADS

    // OkHttp allows five calls to one host. A game's chunks stay on one CDN
    // host, so the extra download permits never start and the rate stays near 10 MB/s.
    fun connectClient(): SteamClient {
        val perHost = DownloadEffort.MAXIMUM.downloads
        val http = OkHttpClient.Builder()
            .dispatcher(Dispatcher().apply {
                maxRequests = 64
                maxRequestsPerHost = perHost
            })
            .build()
        val configuration = SteamConfiguration.create { it.withHttpClient(http) }
        return SteamClient(configuration)
    }

    fun prepareContainer(context: Context, libraryDir: String?, onStatus: (String) -> Unit): Container? {
        synchronized(this) {
            if (!ensureProton(context, onStatus)) return null
            onStatus("Creating the Steam container…")
            val container = ensureContainer(context) ?: return null
            if (!alignProton(context, container, onStatus)) return null
            applyDeviceProfile(context, container)
            attachClientDrive(context, container)
            prepareClient(context)
            if (!libraryDir.isNullOrBlank()) mountDrive(container, File(libraryDir))
            removeSetupShortcut(container)
            return container
        }
    }

    // The installer stub stays next to the private client, not as a library shortcut.
    fun placeSteamClient(context: Context, onStatus: (String) -> Unit): Boolean {
        prepareClient(context)
        val dest = File(steamHome(context), ".steam/SteamSetup.exe")
        if (dest.isFile && dest.length() > 100_000) return true
        onStatus("Saving the Steam client…")
        val saved = downloadSteamSetup(dest)
        if (!saved) Log.e(TAG, "SteamSetup.exe download failed")
        return saved
    }

    private fun removeSetupShortcut(container: Container) {
        File(container.desktopDir, "Steam Setup.desktop").delete()
        File(container.desktopDir, "Steam.desktop").delete()
    }

    private fun ensureProton(context: Context, onStatus: (String) -> Unit): Boolean {
        if (ProtonPackageManager.isInstalled(context, PROTON_ID)) return true
        val info = ProtonPackageManager.getPackage(PROTON_ID) ?: return false
        val archive = File(context.cacheDir, info.fileName)
        onStatus("Downloading Proton 11.0-1…")
        var lastBucket = -1
        val downloaded = ProtonPackageManager.downloadPackage(info, archive) { progress ->
            val bucket = progress / 5 * 5
            if (bucket != lastBucket) {
                lastBucket = bucket
                onStatus("Downloading Proton 11.0-1… $bucket%")
            }
        }
        if (!downloaded) {
            Log.e(TAG, "Proton 11.0-1 download failed")
            return false
        }
        onStatus("Installing Proton 11.0-1…")
        val installed = ProtonPackageManager.installPackage(context, PROTON_ID, archive)
        archive.delete()
        if (!installed) Log.e(TAG, "Proton 11.0-1 install failed")
        return installed
    }

    // An existing Proton 9 prefix keeps Wine 9 DLLs. Replace it once Proton 11 is installed.
    private fun alignProton(context: Context, container: Container, onStatus: (String) -> Unit): Boolean {
        val wineDir = File(container.rootDir, ".wine")
        if (container.wineVersion == PROTON_ID && wineDir.isDirectory) return true
        onStatus("Updating the Steam container to Proton 11.0-1…")
        val backup = File(context.cacheDir, "steam-desktop-backup")
        FileUtils.delete(backup)
        val desktop = container.desktopDir
        if (desktop.isDirectory) desktop.copyRecursively(backup, overwrite = true)
        container.wineVersion = PROTON_ID
        container.saveData()
        FileUtils.delete(wineDir)
        val contents = ContentsManager(context)
        contents.syncContents()
        val extracted = ContainerManager(context).extractContainerPatternFile(
            container, PROTON_ID, contents, container.rootDir, null
        )
        if (backup.isDirectory) {
            container.desktopDir.mkdirs()
            backup.copyRecursively(container.desktopDir, overwrite = true)
            FileUtils.delete(backup)
        }
        if (!extracted) Log.e(TAG, "Proton 11.0-1 prefix extract failed")
        return extracted
    }

    // The downloader creates each file at its final size before the chunks
    // arrive. A write that fails leaves that file full of zeros, and the next
    // run treats the size as proof that the file is done.
    fun removeHollowFiles(library: File) {
        if (!library.isDirectory) return
        library.walkTopDown().onEnter { dir ->
            dir.name != ".steam" && dir.name != ".DepotDownloader"
        }.forEach { file ->
            if (file.isFile && isHollow(file) && !file.delete()) {
                Log.w(TAG, "Could not remove empty file ${file.path}")
            }
        }
    }

    private fun isHollow(file: File): Boolean {
        val size = file.length()
        if (size <= 0L) return false
        return try {
            RandomAccessFile(file, "r").use { input ->
                !hasBytes(input, 0L, size) &&
                    !hasBytes(input, size / 2, size) &&
                    !hasBytes(input, maxOf(0L, size - 4096), size)
            }
        } catch (error: Exception) {
            false
        }
    }

    private fun hasBytes(input: RandomAccessFile, offset: Long, size: Long): Boolean {
        val length = minOf(4096L, size - offset)
        if (length <= 0L) return false
        input.seek(offset)
        val buffer = ByteArray(length.toInt())
        val read = input.read(buffer)
        for (index in 0 until read) {
            if (buffer[index] != 0.toByte()) return true
        }
        return false
    }

    // A hand-copied game lives in <library>/<installDir>, the same folder the
    // downloader writes. The byte total is what the list compares with the
    // published depot size. Each file is still checked when something is missing.
    fun gameFolder(libraryDir: String, installDir: String): File? {
        if (installDir.isBlank()) return null
        return File(libraryDir, installDir)
    }

    // A cancelled install must not stay visible as a partial copy. The folder is
    // only removed when it is the game directory directly under the library.
    fun discardCancelledDownload(context: Context, libraryDir: String, game: SteamGame) {
        val library = File(libraryDir)
        val folder = gameFolder(libraryDir, game.installDir)
        if (folder != null && folder.parentFile?.absolutePath?.trimEnd('/') == library.absolutePath.trimEnd('/')) {
            if (folder.exists()) FileUtils.delete(folder)
        }
        File(prepareClient(context), "steamapps/appmanifest_${game.appId}.acf").delete()
        val staging = File(library, ".DepotDownloader")
        val token = game.appId.toString()
        val mention = Regex("(^|[^0-9])$token([^0-9]|$)")
        for (child in staging.listFiles().orEmpty()) {
            if (mention.containsMatchIn(child.name)) FileUtils.delete(child)
        }
    }

    fun copiedBytes(libraryDir: String, games: List<SteamGame>): Map<Int, Long> {
        val measured = HashMap<Int, Long>()
        for (game in games) {
            val folder = gameFolder(libraryDir, game.installDir) ?: continue
            if (!folder.isDirectory) continue
            val bytes = directoryBytes(folder)
            if (bytes > 0L) measured[game.appId] = bytes
        }
        return measured
    }

    // The downloader skips a file once its size matches. A folder that already
    // holds the published size, and the executable Steam names, is that case.
    fun copyCovers(libraryDir: String, game: SteamGame, copied: Long, expectedBytes: Long? = game.installBytes): Boolean {
        val total = expectedBytes ?: return false
        if (copied < total || game.launchExe.isBlank()) return false
        val folder = gameFolder(libraryDir, game.installDir) ?: return false
        val relative = game.launchExe.replace('\\', '/').trimStart('/')
        return File(folder, relative).isFile
    }

    private fun directoryBytes(dir: File): Long {
        var total = 0L
        val pending = ArrayDeque<File>()
        pending.add(dir)
        while (pending.isNotEmpty()) {
            val children = pending.removeFirst().listFiles() ?: continue
            for (child in children) {
                if (child.isDirectory) {
                    if (child.name != ".DepotDownloader") pending.add(child)
                } else if (child.isFile) {
                    total += child.length()
                }
            }
        }
        return total
    }

    fun installedAppIds(context: Context): Set<Int> {
        val container = findContainer(context) ?: return emptySet()
        val ids = HashSet<Int>()
        for (file in container.desktopDir.listFiles().orEmpty()) {
            if (!file.isFile || !file.name.endsWith(".desktop")) continue
            val id = Shortcut(container, file).getExtra("steamAppId", "").toIntOrNull() ?: continue
            if (id > 0) ids.add(id)
        }
        return ids
    }

    // The shortcut records the game folder. Its parent is the library that holds it.
    fun installedLibraries(context: Context): Map<Int, String> {
        val container = findContainer(context) ?: return emptyMap()
        val found = HashMap<Int, String>()
        for (file in container.desktopDir.listFiles().orEmpty()) {
            if (!file.isFile || !file.name.endsWith(".desktop")) continue
            val shortcut = Shortcut(container, file)
            val id = shortcut.getExtra("steamAppId", "").toIntOrNull() ?: continue
            if (id <= 0) continue
            val work = shortcut.getExtra("steamWorkDir", "").trim().replace("\"", "")
            if (work.isEmpty()) continue
            val library = File(work).parentFile?.absolutePath?.trimEnd('/')
            if (!library.isNullOrEmpty()) found[id] = library
        }
        return found
    }

    // Removes the library shortcut and the game folder under the chosen library.
    // The hidden Steam client stays.
    fun uninstallGame(context: Context, game: SteamGame, libraryDir: String): String {
        val library = File(libraryDir)
        val container = findContainer(context)
        val shortcuts = container?.desktopDir?.listFiles().orEmpty().filter { file ->
            file.isFile && file.name.endsWith(".desktop") &&
                Shortcut(container, file).getExtra("steamAppId", "") == game.appId.toString()
        }
        val dirs = LinkedHashSet<File>()
        if (container != null) {
            for (file in shortcuts) {
                val dir = installDirectory(library, Shortcut(container, file))
                if (dir != null) dirs.add(dir)
            }
        }
        // A hand-copied game has the folder and no shortcut yet.
        gameFolder(libraryDir, game.installDir)?.takeIf { folder ->
            folder.isDirectory &&
                folder.parentFile?.absolutePath?.trimEnd('/') == library.absolutePath.trimEnd('/')
        }?.let { dirs.add(it) }
        if (shortcuts.isEmpty() && dirs.isEmpty()) return "${game.name} is not installed."
        for (dir in dirs) {
            if (!dir.exists()) continue
            if (!FileUtils.delete(dir)) return "${game.name} could not be removed."
        }
        for (file in shortcuts) {
            file.delete()
            val base = file.path.removeSuffix(".desktop")
            File("$base.lnk").delete()
            File("$base.bat").delete()
        }
        val client = prepareClient(context)
        File(client, "steamapps/appmanifest_${game.appId}.acf").delete()
        File(client, "steamapps/workshop/appworkshop_${game.appId}.acf").delete()
        return "${game.name} was uninstalled."
    }

    fun attachDownloadedGame(context: Context, game: SteamGame, libraryDir: String): String {
        val root = File(libraryDir)
        val located = locateGame(root, game.launchExe)
            ?: return "${game.name} downloaded to $libraryDir. No executable was found for a shortcut."
        SteamPatches.apply(libraryDir, game.appId)
        val container = prepareContainer(context, libraryDir) { }
            ?: return "${game.name} downloaded, but the container could not be created."
        writeShortcut(context, container, game, located)
        return "${game.name} is in the library. The shortcut starts the executable. The Steam client is not in the container yet, so a DRM game will not launch until the next step."
    }

    private fun findContainer(context: Context): Container? {
        val manager = ContainerManager(context)
        val existingId = SteamStore.containerId(context)
        return manager.containers.firstOrNull { it.id == existingId }
            ?: manager.containers.firstOrNull { it.name == CONTAINER_NAME }
    }

    // The folder must be a game directory inside the library, never the library itself.
    private fun installDirectory(library: File, shortcut: Shortcut): File? {
        val libraryPath = library.absolutePath.trimEnd('/')
        val fromExtra = shortcut.getExtra("steamWorkDir", "").trim().replace("\"", "")
        val fromExe = shortcut.path.orEmpty().replace("\"", "").trim()
        var dir = when {
            fromExtra.isNotEmpty() -> File(fromExtra)
            fromExe.isNotEmpty() -> File(fromExe).parentFile
            else -> null
        } ?: return null
        var guard = 0
        while (guard++ < 8) {
            val parent = dir.parentFile ?: return null
            if (parent.absolutePath.trimEnd('/') == libraryPath) {
                if (dir.name.startsWith(".")) return null
                return dir
            }
            dir = parent
        }
        return null
    }

    private fun ensureContainer(context: Context): Container? {
        val existing = findContainer(context)
        if (existing != null) {
            SteamStore.saveContainerId(context, existing.id)
            return existing
        }
        val data = JSONObject()
        data.put("name", CONTAINER_NAME)
        data.put("wineVersion", PROTON_ID)
        data.put("startupSelection", Container.STARTUP_SELECTION_NORMAL.toInt())
        val contents = ContentsManager(context)
        contents.syncContents()
        val created = createOnMain(ContainerManager(context), data, contents)
        if (created != null) SteamStore.saveContainerId(context, created.id)
        return created
    }

    // createContainerAsync binds its callback to the calling thread's looper.
    private fun createOnMain(manager: ContainerManager, data: JSONObject, contents: ContentsManager): Container? {
        val latch = CountDownLatch(1)
        val created = arrayOfNulls<Container>(1)
        Handler(Looper.getMainLooper()).post {
            manager.createContainerAsync(data, contents) { container ->
                created[0] = container
                latch.countDown()
            }
        }
        latch.await(15, TimeUnit.MINUTES)
        return created[0]
    }

    fun mountDrive(container: Container, directory: File) {
        directory.mkdirs()
        val path = directory.absolutePath
        val drives = container.drives
        if (drives.contains(path)) return
        val used = Regex("[A-Z]:").findAll(drives).map { it.value[0] }.toSet()
        val letter = (('S'..'Z') + ('G'..'R')).firstOrNull { it !in used } ?: return
        container.drives = drives + letter + ":" + path
        container.saveData()
    }

    // A new container keeps version= blank. Launch then asks Vulkan for a patch number and dies
    // on "Unknown". This device's working containers use the Adreno Turnip driver.
    private fun applyDeviceProfile(context: Context, container: Container) {
        val turnip = GPUInformation.isDriverSupported(DefaultVersion.WRAPPER_ADRENO, context)
        val driver = if (turnip) DefaultVersion.WRAPPER_ADRENO else DefaultVersion.WRAPPER
        if (container.graphicsDriverConfig.contains("version=;")) {
            container.setGraphicsDriver(if (turnip) "freedreno" else Container.DEFAULT_GRAPHICS_DRIVER)
            container.setGraphicsDriverConfig(
                Container.DEFAULT_GRAPHICSDRIVERCONFIG.replace("version=", "version=$driver")
            )
        }
        if (container.getDXWrapperConfig().isNullOrEmpty()) {
            container.setDXWrapper(Container.DEFAULT_DXWRAPPER)
            container.setDXWrapperConfig(Container.DEFAULT_DXWRAPPERCONFIG)
        }
        if (container.emulator.isNullOrEmpty()) container.setEmulator(Container.DEFAULT_EMULATOR)
        if (container.getFEXCoreVersion().isNullOrEmpty()) container.setFEXCoreVersion(DefaultVersion.FEXCORE)
        if (container.box64Version.isNullOrEmpty()) container.setBox64Version(DefaultVersion.WOWBOX64)
        container.saveData()
    }

    private fun downloadSteamSetup(dest: File): Boolean {
        dest.parentFile?.mkdirs()
        val tmp = File(dest.parentFile, dest.name + ".part")
        FileUtils.delete(tmp)
        return try {
            val connection = (URL(STEAM_SETUP_URL).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 20000
                readTimeout = 60000
                setRequestProperty("User-Agent", "Winlator")
            }
            connection.inputStream.use { input ->
                FileOutputStream(tmp).use { output -> input.copyTo(output) }
            }
            connection.disconnect()
            val header = ByteArray(2)
            val exe = FileInputStream(tmp).use { it.read(header) == 2 && header[0] == 'M'.code.toByte() && header[1] == 'Z'.code.toByte() }
            if (!exe || tmp.length() < 100_000) {
                FileUtils.delete(tmp)
                false
            } else {
                FileUtils.delete(dest)
                tmp.renameTo(dest)
            }
        } catch (error: Exception) {
            Log.e(TAG, "SteamSetup.exe download failed", error)
            FileUtils.delete(tmp)
            false
        }
    }

    private fun writeShortcut(context: Context, container: Container, game: SteamGame, located: LocatedGame) {
        val safeName = game.name.replace(Regex("[\\\\/:*?\"<>|]"), " ").trim().ifEmpty { "Steam ${game.appId}" }
        // steamclient reads steam_appid.txt from the working directory. That directory
        // is the install folder, which is not always the folder that holds the exe.
        writeAppId(located.workDir, game.appId)
        writeAppId(located.exe.parentFile, game.appId)
        val directX12 = DirectXProbe.requiresDirectX12(located.workDir, located.exe)
        if (directX12) Log.i(TAG, "${game.name} needs DirectX 12; the shortcut enables VKD3D")
        val extra = buildString {
            append("steamAppId=").append(game.appId).append('\n')
            if (game.launchArgs.isNotBlank()) {
                append("execArgs=").append(game.launchArgs.replace('\n', ' ')).append('\n')
            }
            append("steamWorkDir=").append(located.workDir.absolutePath).append('\n')
            if (located.relativeExe.isNotEmpty()) append("steamExe=").append(located.relativeExe).append('\n')
            if (directX12) append(directX12Wrapper(context, container))
        }
        writeExeShortcut(container, safeName, located.exe, "", extra)
    }

    // The container default leaves vkd3dVersion=None, which restores Wine's d3d12.dll.
    private fun directX12Wrapper(context: Context, container: Container): String {
        val current = container.getDXWrapperConfig().orEmpty().ifBlank { Container.DEFAULT_DXWRAPPERCONFIG }
        val config = KeyValueSet(current)
        val vkd3d = config.get("vkd3dVersion")
        if (vkd3d.isBlank() || vkd3d.equals("None", ignoreCase = true)) {
            config.put("vkd3dVersion", preferredVkd3d(context))
        }
        if (versionParts(config.get("version"))[0] < 2) config.put("version", VKD3D_DXVK)
        return "dxwrapper=" + Container.DEFAULT_DXWRAPPER + "\ndxwrapperConfig=" + config + "\n"
    }

    private fun preferredVkd3d(context: Context): String {
        return try {
            val contents = ContentsManager(context)
            contents.syncContents()
            val installed = contents.getInstalledProfiles(ContentProfile.ContentType.CONTENT_TYPE_VKD3D)
                .map { it.verName.orEmpty() }
                .filter { it.isNotBlank() && !it.equals("None", ignoreCase = true) }
                .maxWithOrNull { left, right -> compareVersion(left, right) }
            if (installed != null && compareVersion(installed, BUNDLED_VKD3D) > 0) installed else BUNDLED_VKD3D
        } catch (error: Exception) {
            Log.w(TAG, "Could not read installed VKD3D versions", error)
            BUNDLED_VKD3D
        }
    }

    private fun compareVersion(left: String, right: String): Int {
        val a = versionParts(left)
        val b = versionParts(right)
        for (index in 0..2) {
            val difference = a[index] - b[index]
            if (difference != 0) return difference
        }
        return 0
    }

    private fun versionParts(value: String): IntArray {
        val parts = Regex("\\d+").findAll(value).map { it.value.toIntOrNull() ?: 0 }.toList()
        return intArrayOf(parts.getOrElse(0) { 0 }, parts.getOrElse(1) { 0 }, parts.getOrElse(2) { 0 })
    }

    private fun writeAppId(dir: File?, appId: Int) {
        if (dir == null || appId <= 0) return
        try {
            File(dir, "steam_appid.txt").writeText("$appId\n")
        } catch (error: Exception) {
            Log.w(TAG, "Could not write steam_appid.txt", error)
        }
    }

    private fun writeExeShortcut(container: Container, name: String, exe: File, args: String, extra: String = ""): File {
        val desktop = container.desktopDir
        desktop.mkdirs()
        val file = File(desktop, "$name.desktop")
        val root = container.rootDir.absolutePath
        val marker = "/imagefs"
        val guestHome = if (root.contains(marker)) {
            root.substring(root.indexOf(marker) + marker.length)
        } else {
            "/home/${ImageFs.USER}-${container.id}"
        }
        val winePrefix = "$guestHome/.wine"
        val content = buildString {
            append("[Desktop Entry]\n")
            append("Name=").append(name).append('\n')
            append("Exec=env WINEPREFIX=\"").append(winePrefix).append("\" wine \"")
            append(exe.absolutePath).append("\"")
            if (args.isNotEmpty()) append(' ').append(args)
            append('\n')
            append("Type=Application\n")
            append("container_id:").append(container.id).append('\n')
            append("\n[Extra Data]\n")
            append(extra)
        }
        FileUtils.writeString(file, content)
        return file
    }

    private data class LocatedGame(val exe: File, val workDir: File, val relativeExe: String)

    // Prefer the executable Steam names. The biggest exe in a depot can be a
    // database or a dedicated server, and launching it fails with a missing path.
    private fun locateGame(libraryDir: File, launchExe: String): LocatedGame? {
        val folders = libraryDir.listFiles()
            ?.filter { it.isDirectory && !it.name.startsWith(".") }
            ?.sortedByDescending { it.lastModified() }
            ?: return null
        if (launchExe.isNotEmpty()) {
            val relative = launchExe.replace('\\', '/').trimStart('/')
            for (folder in folders) {
                val exe = File(folder, relative)
                if (exe.isFile) return LocatedGame(exe, folder, relative)
            }
        }
        for (folder in folders) {
            val exe = gameExe(folder) ?: continue
            return LocatedGame(exe, exe.parentFile ?: folder, "")
        }
        return null
    }

    // Redistributables are often the largest exe in a Steam depot. Skip those folders.
    private fun gameExe(folder: File): File? {
        val found = ArrayList<File>()
        fun walk(dir: File, depth: Int) {
            if (depth > 4) return
            for (child in dir.listFiles() ?: return) {
                if (child.isDirectory) {
                    if (!skippedDirectory(child.name)) walk(child, depth + 1)
                } else if (child.name.endsWith(".exe", ignoreCase = true) && !skippedExe(child.name)) {
                    found.add(child)
                }
            }
        }
        walk(folder, 0)
        return found.maxByOrNull { it.length() }
    }

    private fun skippedDirectory(name: String): Boolean {
        val lower = name.lowercase()
        return lower.startsWith(".") || lower.startsWith("_") ||
            lower.contains("redist") || lower.contains("directx") || lower.contains("dotnet") ||
            lower == "cloud" || lower == "mongodb"
    }

    private fun skippedExe(name: String): Boolean {
        val lower = name.lowercase()
        return lower.contains("unins") || lower.contains("crash") || lower.contains("setup") ||
            lower.contains("vcredist") || lower.contains("vc_redist") || lower.contains("dxsetup") ||
            lower.contains("dotnet") || lower == "steam.exe" || lower == "steamsetup.exe" ||
            lower == "mongod.exe" || lower == "mongo.exe" || lower.startsWith("mongo")
    }
}
