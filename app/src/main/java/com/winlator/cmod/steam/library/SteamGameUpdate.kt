package com.winlator.cmod.steam.library

import android.content.Context
import android.util.Log
import com.winlator.cmod.container.Container
import com.winlator.cmod.steam.core.SteamCrypto
import com.winlator.cmod.steam.core.SteamStore
import com.winlator.cmod.steam.core.SteamWifi
import `in`.dragonbra.javasteam.depotdownloader.DepotDownloader
import `in`.dragonbra.javasteam.depotdownloader.IDownloadListener
import `in`.dragonbra.javasteam.depotdownloader.data.AppItem
import `in`.dragonbra.javasteam.depotdownloader.data.DownloadItem
import `in`.dragonbra.javasteam.enums.EResult
import `in`.dragonbra.javasteam.steam.handlers.steamapps.License
import `in`.dragonbra.javasteam.steam.handlers.steamapps.PICSRequest
import `in`.dragonbra.javasteam.steam.handlers.steamapps.SteamApps
import `in`.dragonbra.javasteam.steam.handlers.steamapps.callback.LicenseListCallback
import `in`.dragonbra.javasteam.steam.handlers.steamuser.LogOnDetails
import `in`.dragonbra.javasteam.steam.handlers.steamuser.SteamUser
import `in`.dragonbra.javasteam.steam.handlers.steamuser.callback.LoggedOnCallback
import `in`.dragonbra.javasteam.steam.steamclient.SteamClient
import `in`.dragonbra.javasteam.steam.steamclient.callbackmgr.CallbackManager
import `in`.dragonbra.javasteam.steam.steamclient.callbacks.ConnectedCallback
import `in`.dragonbra.javasteam.types.KeyValue
import java.io.File
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

// The game asks Steam for the installed build. With no appmanifest, or an old
// one, Steam answers that the version is wrong and the game tells the user to
// restart Steam. This checks the public build before launch and downloads the
// depots that changed, then writes the record Steam reads.
object SteamGameUpdate {
    private const val TAG = "WinlatorSteam"

    // The wizard writes this after a copied folder is accepted, so the next
    // launch sees the public build and does not download those files again.
    fun writeLaunchRecord(
        apps: SteamApps,
        appId: Int,
        record: File,
        steamId: String?,
        licensed: Set<Int>,
        disabled: Set<Int>,
    ) {
        val info = publishedBuild(apps, appId, licensed, disabled) ?: return
        writeRecord(record, info, steamId)
    }

    @JvmStatic
    fun ensureCurrent(context: Context, container: Container?, appIdText: String, onStatus: SteamPackages.Status) {
        val appId = appIdText.filter { it.isDigit() }.toIntOrNull() ?: return
        if (appId <= 0 || container == null) return
        val clientDir = SteamClientLaunch.clientDir(context, container) ?: return
        if (!File(clientDir, "steamclient.dll").isFile && !File(clientDir, "steam.exe").isFile) return
        val library = SteamStore.libraryDir(context) ?: return
        val account = SteamStore.account(context) ?: return
        val token = SteamStore.refreshToken(context) ?: return
        try {
            onStatus.report("Checking the game version…")
            val outcome = withSteam(account, token) { steam, apps, licenses ->
                val licensed = licensedAppIds(apps, licenses)
                val disabled = SteamStore.disabledDlc(context)[appId].orEmpty()
                val info = publishedBuild(apps, appId, licensed, disabled) ?: return@withSteam UpdateOutcome.UNKNOWN
                val record = File(clientDir, "steamapps/appmanifest_$appId.acf")
                if (record.isFile && sameBuild(record, info)) return@withSteam UpdateOutcome.CURRENT
                onStatus.report("Updating ${info.name}…")
                download(context, steam, licenses, info, onStatus)
                writeRecord(record, info, SteamStore.steamId(context))
                UpdateOutcome.UPDATED
            }
            if (outcome == UpdateOutcome.UNKNOWN) onStatus.report("Could not check the game version")
            else onStatus.report("Game is up to date")
        } catch (error: Exception) {
            Log.w(TAG, "Could not check the game version", error)
            onStatus.report("Could not check the game version")
        }
    }

    private fun publishedBuild(
        apps: SteamApps,
        appId: Int,
        licensed: Set<Int>,
        disabled: Set<Int>,
    ): PublishedBuild? {
        val result = apps.picsGetProductInfo(listOf(PICSRequest(appId)), emptyList(), false)
            .toFuture().get(40, TimeUnit.SECONDS)
        val product = result.results.firstNotNullOfOrNull { it.apps[appId] } ?: return null
        val values = product.keyValues
        val name = values["common"]["name"].asString()?.trim().orEmpty().ifBlank { "App $appId" }
        val depots = values["depots"]
        val buildId = depots["branches"]["public"]["buildid"].asString()?.trim().orEmpty()
        val selected = windowsDepots(depots, licensed)
            .filter { it.dlcAppId == 0 || it.dlcAppId !in disabled }
        val pins = selected.filter { it.manifest.isNotEmpty() }
        if (buildId.isEmpty() || pins.isEmpty()) return null
        val installDir = depots["installdir"].asString()?.trim().orEmpty()
            .ifBlank { values["config"]["installdir"].asString()?.trim().orEmpty() }
            .ifBlank { "app$appId" }
        val limited = if (disabled.isNotEmpty()) selected.map { it.id } else emptyList()
        return PublishedBuild(appId, name, installDir, buildId, pins, limited)
    }

    private fun sameBuild(record: File, info: PublishedBuild): Boolean {
        val text = try {
            record.readText()
        } catch (_: Exception) {
            return false
        }
        val buildId = Regex("\"buildid\"\\s+\"(\\d+)\"").find(text)?.groupValues?.getOrNull(1)
        if (buildId != info.buildId) return false
        val installed = Regex("\"manifest\"\\s+\"(\\d+)\"").findAll(text).map { it.groupValues[1] }.toSet()
        return info.depots.all { it.manifest in installed }
    }

    private fun download(
        context: Context,
        steam: SteamClient,
        licenses: List<License>,
        info: PublishedBuild,
        onStatus: SteamPackages.Status,
    ) {
        val failure = AtomicReference<Throwable?>(null)
        val library = SteamStore.libraryDir(context) ?: return
        SteamLibrary.removeHollowFiles(File(library))
        SteamWifi.hold(context)
        val writers = SteamLibrary.fileWriters(context, library)
        try {
            DepotDownloader(
                steam, licenses, false, false,
                SteamLibrary.downloadThreads(context, library),
                SteamLibrary.decompressThreads(context, library),
                writers
            ).use { downloader ->
            downloader.addListener(object : IDownloadListener {
                override fun onItemAdded(item: DownloadItem) {}
                override fun onDownloadStarted(item: DownloadItem) {
                    onStatus.report("Updating ${info.name}…")
                }
                override fun onDownloadCompleted(item: DownloadItem) {}
                override fun onDownloadFailed(item: DownloadItem, error: Throwable) {
                    Log.e(TAG, "game update failed", error)
                    failure.set(error)
                }
                override fun onStatusUpdate(message: String) {
                    onStatus.report(message)
                }
                override fun onFileCompleted(depotId: Int, fileName: String, depotPercentComplete: Float) {
                    val percent = (depotPercentComplete * 100f).toInt().coerceIn(0, 100)
                    onStatus.report("${info.name}: $percent%")
                }
                override fun onDepotCompleted(depotId: Int, compressedBytes: Long, uncompressedBytes: Long) {}
            })
            downloader.add(
                AppItem(
                    appId = info.appId,
                    installToGameNameDirectory = true,
                    installDirectory = library,
                    branch = "public",
                    os = "windows",
                    osArch = "64",
                    language = "english",
                    depot = info.limitedDepots,
                )
            )
            downloader.finishAdding()
            downloader.awaitCompletion()
            }
        } finally {
            SteamWifi.release()
        }
        val error = failure.get()
        if (error != null) throw IOException(error.message ?: "Game update failed.", error)
        SteamPatches.apply(library, info.appId)
    }

    private fun writeRecord(record: File, info: PublishedBuild, steamId: String?) {
        record.parentFile?.mkdirs()
        val owner = steamId?.toLongOrNull()?.and(0xFFFFFFFFL)?.toString() ?: "0"
        val size = info.depots.sumOf { it.size }
        val text = buildString {
            append("\"AppState\"\n{\n")
            append("\t\"appid\"\t\t\"").append(info.appId).append("\"\n")
            append("\t\"Universe\"\t\t\"1\"\n")
            append("\t\"name\"\t\t\"").append(acf(info.name)).append("\"\n")
            append("\t\"StateFlags\"\t\t\"4\"\n")
            append("\t\"installdir\"\t\t\"").append(acf(info.installDir)).append("\"\n")
            append("\t\"LastUpdated\"\t\t\"").append(System.currentTimeMillis() / 1000L).append("\"\n")
            append("\t\"SizeOnDisk\"\t\t\"").append(size).append("\"\n")
            append("\t\"buildid\"\t\t\"").append(info.buildId).append("\"\n")
            append("\t\"LastOwner\"\t\t\"").append(owner).append("\"\n")
            append("\t\"UpdateResult\"\t\t\"0\"\n")
            append("\t\"BytesToDownload\"\t\t\"0\"\n")
            append("\t\"BytesDownloaded\"\t\t\"0\"\n")
            append("\t\"BytesToStage\"\t\t\"0\"\n")
            append("\t\"BytesStaged\"\t\t\"0\"\n")
            append("\t\"AutoUpdateBehavior\"\t\t\"0\"\n")
            append("\t\"InstalledDepots\"\n\t{\n")
            for (depot in info.depots) {
                append("\t\t\"").append(depot.id).append("\"\n\t\t{\n")
                append("\t\t\t\"manifest\"\t\t\"").append(depot.manifest).append("\"\n")
                append("\t\t\t\"size\"\t\t\"").append(depot.size).append("\"\n")
                append("\t\t}\n")
            }
            append("\t}\n\t\"MountedDepots\"\n\t{\n")
            for (depot in info.depots) {
                append("\t\t\"").append(depot.id).append("\"\t\t\"").append(depot.manifest).append("\"\n")
            }
            append("\t}\n\t\"UserConfig\"\n\t{\n\t\t\"language\"\t\t\"english\"\n\t}\n")
            append("\t\"MountedConfig\"\n\t{\n\t\t\"language\"\t\t\"english\"\n\t}\n}\n")
        }
        record.writeText(text)
    }

    private fun acf(value: String): String = value.replace("\\", "\\\\").replace("\"", "")

    private fun <T> withSteam(account: String, token: String, block: (SteamClient, SteamApps, List<License>) -> T): T {
        SteamCrypto.install()
        val steam = SteamLibrary.connectClient()
        val user = steam.getHandler(SteamUser::class.java) ?: throw IOException("Steam user handler is missing.")
        val apps = steam.getHandler(SteamApps::class.java) ?: throw IOException("Steam apps handler is missing.")
        val callbacks = CallbackManager(steam)
        val loggedOn = CompletableFuture<LoggedOnCallback>()
        val licenseList = CompletableFuture<List<License>>()
        callbacks.subscribe(ConnectedCallback::class.java) {
            val details = LogOnDetails()
            details.username = account
            details.accessToken = token
            details.shouldRememberPassword = true
            // Not the wizard session and not a desktop client, so this check does not kick either.
            details.loginID = 24012
            user.logOn(details)
        }
        callbacks.subscribe(LoggedOnCallback::class.java) { loggedOn.complete(it) }
        callbacks.subscribe(LicenseListCallback::class.java) {
            if (it.result == EResult.OK) licenseList.complete(it.licenseList ?: emptyList())
        }
        val running = AtomicBoolean(true)
        val pump = thread(name = "steam-update", isDaemon = true) {
            while (running.get()) {
                try {
                    callbacks.runWaitCallbacks(200L)
                } catch (_: Throwable) {
                }
            }
        }
        try {
            steam.connect()
            val logon = loggedOn.get(40, TimeUnit.SECONDS)
            if (logon.result != EResult.OK) {
                throw IOException("Steam rejected the version check (${logon.result}).")
            }
            val licenses = licenseList.get(20, TimeUnit.SECONDS)
            return block(steam, apps, licenses)
        } finally {
            running.set(false)
            try {
                steam.disconnect()
            } catch (_: Exception) {
            }
            pump.join(1000)
        }
    }

    internal fun licensedAppIds(apps: SteamApps, licenses: List<License>): Set<Int> {
        val packageRequests = licenses.take(400).map { PICSRequest(it.packageID, it.accessToken) }
        val appIds = LinkedHashSet<Int>()
        for (chunk in packageRequests.chunked(40)) {
            val result = apps.picsGetProductInfo(emptyList(), chunk, false).toFuture().get(40, TimeUnit.SECONDS)
            for (callback in result.results) {
                for (product in callback.packages.values) {
                    collectAppIds(product.keyValues, appIds)
                }
            }
        }
        return appIds
    }

    private fun collectAppIds(node: KeyValue, into: MutableSet<Int>) {
        if (node.name == "appids") {
            for (child in node.children) {
                val value = child.asInteger(0)
                if (value > 0) into.add(value)
                val text = child.asString()?.toIntOrNull()
                if (text != null && text > 0) into.add(text)
            }
        }
        for (child in node.children) collectAppIds(child, into)
    }

    private enum class UpdateOutcome { CURRENT, UPDATED, UNKNOWN }

    private data class PublishedBuild(
        val appId: Int,
        val name: String,
        val installDir: String,
        val buildId: String,
        val depots: List<SteamDepotPin>,
        val limitedDepots: List<Int>,
    )
}
