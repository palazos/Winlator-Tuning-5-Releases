package com.winlator.cmod.steam.session

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.winlator.cmod.steam.core.SteamCrypto
import com.winlator.cmod.steam.core.SteamStore
import com.winlator.cmod.steam.core.SteamWifi
import com.winlator.cmod.steam.library.SteamGameUpdate
import com.winlator.cmod.steam.library.SteamLibrary
import com.winlator.cmod.steam.library.installDirName
import com.winlator.cmod.steam.library.windowsDepots
import com.winlator.cmod.steam.ui.SteamEntry
import `in`.dragonbra.javasteam.depotdownloader.DepotDownloader
import `in`.dragonbra.javasteam.depotdownloader.IDownloadListener
import `in`.dragonbra.javasteam.depotdownloader.data.AppItem
import `in`.dragonbra.javasteam.depotdownloader.data.DownloadItem
import `in`.dragonbra.javasteam.enums.EResult
import `in`.dragonbra.javasteam.steam.authentication.AuthSessionDetails
import `in`.dragonbra.javasteam.steam.authentication.IAuthenticator
import `in`.dragonbra.javasteam.steam.authentication.IChallengeUrlChanged
import `in`.dragonbra.javasteam.steam.authentication.QrAuthSession
import `in`.dragonbra.javasteam.steam.handlers.steamapps.License
import `in`.dragonbra.javasteam.steam.handlers.steamapps.PICSRequest
import `in`.dragonbra.javasteam.steam.handlers.steamapps.SteamApps
import `in`.dragonbra.javasteam.steam.handlers.steamapps.callback.LicenseListCallback
import `in`.dragonbra.javasteam.steam.handlers.steamuser.LogOnDetails
import `in`.dragonbra.javasteam.steam.handlers.steamuser.SteamUser
import `in`.dragonbra.javasteam.steam.handlers.steamuser.callback.LoggedOffCallback
import `in`.dragonbra.javasteam.steam.handlers.steamuser.callback.LoggedOnCallback
import `in`.dragonbra.javasteam.steam.steamclient.SteamClient
import `in`.dragonbra.javasteam.steam.steamclient.callbackmgr.CallbackManager
import `in`.dragonbra.javasteam.steam.steamclient.callbacks.ConnectedCallback
import `in`.dragonbra.javasteam.steam.steamclient.callbacks.DisconnectedCallback
import `in`.dragonbra.javasteam.types.KeyValue
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.concurrent.thread

data class SteamDlc(
    val appId: Int,
    val name: String,
    val installBytes: Long,
    val depotIds: List<Int>,
)

data class SteamGame(
    val appId: Int,
    val name: String,
    val launchExe: String = "",
    val launchArgs: String = "",
    // Uncompressed public-branch size for the depots this installer would fetch.
    val installBytes: Long? = null,
    // Folder name Steam publishes for this app, directly under the chosen library.
    val installDir: String = "",
    // Client icon hash from product info. Empty when the app has no icon.
    val iconHash: String = "",
    val dlcs: List<SteamDlc> = emptyList(),
    val baseDepotIds: List<Int> = emptyList(),
    // Uncompressed size of every depot this installer knows, including DLC.
    val depotBytes: Map<Int, Long> = emptyMap(),
    // Steam's own "anti-cheat disabled" launch entry, when the game publishes one.
    val unprotectedExe: String = "",
    val unprotectedArgs: String = "",
    // The product info names Easy Anti-Cheat and does not publish a way to turn it off.
    val antiCheatLocked: Boolean = false,
) {
    fun chosenBytes(disabled: Set<Int>): Long? {
        val full = installBytes ?: return null
        if (dlcs.isEmpty() || disabled.isEmpty()) return full
        val dropped = dlcs.filter { it.appId in disabled }.sumOf { it.installBytes }
        return (full - dropped).coerceAtLeast(0L)
    }

    // Empty means nothing to fetch. An empty list handed to the downloader
    // would make it take every depot the account can use, DLC included.
    fun chosenDepotIds(disabled: Set<Int>): List<Int> {
        val ids = ArrayList(baseDepotIds)
        for (dlc in dlcs) if (dlc.appId !in disabled) ids.addAll(dlc.depotIds)
        return ids
    }

    fun chosenDepotBytes(disabled: Set<Int>): Map<Int, Long> {
        val sizes = LinkedHashMap<Int, Long>()
        for (id in chosenDepotIds(disabled)) sizes[id] = depotBytes[id] ?: 0L
        return sizes
    }
}

enum class SteamPhase {
    CONNECTING, CREDENTIALS, GUARD, LIBRARY, DOWNLOADING, FAILED
}

enum class SteamWizard {
    FOLDER, GAMES, INSTALL
}

// fraction is null until the install size is known. bytesPerSecond and
// remainingMillis stay negative until one second of chunks has been measured.
// doneBytes and totalBytes are the selected install size, not every owned DLC.
data class InstallProgress(
    val fraction: Float?,
    val bytesPerSecond: Long,
    val remainingMillis: Long,
    val doneBytes: Long = 0L,
    val totalBytes: Long = 0L,
)

// One Steam session for the process. The callback thread only pumps events.
// Login, the library read and the download run on a worker so that pump stays alive.
object SteamSession {
    private const val TAG = "WinlatorSteam"

    @Volatile var phase: SteamPhase = SteamPhase.CONNECTING
        private set
    @Volatile var status: String = "Connecting…"
        private set
    @Volatile var account: String? = null
        private set
    @Volatile var qr: Bitmap? = null
        private set
    @Volatile var guardHint: String? = null
        private set
    @Volatile var games: List<SteamGame> = emptyList()
        private set
    @Volatile var libraryDir: String? = null
        private set
    @Volatile var wizard: SteamWizard = SteamWizard.FOLDER
        private set
    @Volatile var selectedIds: Set<Int> = emptySet()
        private set
    @Volatile var installedIds: Set<Int> = emptySet()
        private set
    // Library path for each installed game. The list shows Private or this path.
    @Volatile var installedLibraries: Map<Int, String> = emptyMap()
        private set
    // Bytes already in <library>/<installDir> for each app. The list uses this
    // against the published depot size. The download still checks each file.
    @Volatile var copiedBytes: Map<Int, Long> = emptyMap()
        private set
    // DLC app ids the user turned off, per game. Absent means every owned DLC stays on.
    @Volatile var disabledDlc: Map<Int, Set<Int>> = emptyMap()
        private set
    @Volatile var installProgress: InstallProgress? = null
        private set
    @Volatile var installingAppId: Int? = null
        private set

    private val main = Handler(Looper.getMainLooper())
    private val listeners = LinkedHashSet<() -> Unit>()
    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "steam-worker").apply { isDaemon = true }
    }
    private val authenticator = UiAuthenticator()
    private val started = AtomicBoolean(false)
    private val busy = AtomicBoolean(false)
    private val cancelRequested = AtomicBoolean(false)
    private val downloadGeneration = AtomicInteger(0)
    @Volatile private var activeDownload: DepotDownloader? = null
    @Volatile private var guardCode: CompletableFuture<String>? = null

    private lateinit var appContext: Context
    private var client: SteamClient? = null
    private var user: SteamUser? = null
    private var apps: SteamApps? = null
    private var manager: CallbackManager? = null
    private var licenses: List<License> = emptyList()
    private var ownedAppIds: Set<Int> = emptySet()
    private var libraryRequested = false
    private var usedStoredToken = false
    private var preferPassword = false

    fun listen(listener: () -> Unit): () -> Unit {
        synchronized(listeners) { listeners.add(listener) }
        return {
            synchronized(listeners) { listeners.remove(listener) }
        }
    }

    fun open(context: Context) {
        SteamCrypto.install()
        appContext = context.applicationContext
        libraryDir = SteamStore.libraryDir(appContext)
        disabledDlc = SteamStore.disabledDlc(appContext)
        authenticator.ask = { hint ->
            val future = CompletableFuture<String>()
            guardCode = future
            guardHint = hint
            setPhase(SteamPhase.GUARD, hint)
            future
        }
        authenticator.confirm = {
            guardHint = "Confirm the login in the Steam app."
            changed()
        }
        if (!started.compareAndSet(false, true)) {
            changed()
            return
        }
        val steam = SteamLibrary.connectClient()
        val callbacks = CallbackManager(steam)
        client = steam
        manager = callbacks
        user = steam.getHandler(SteamUser::class.java)
        apps = steam.getHandler(SteamApps::class.java)
        callbacks.subscribe(ConnectedCallback::class.java, ::onConnected)
        callbacks.subscribe(DisconnectedCallback::class.java, ::onDisconnected)
        callbacks.subscribe(LoggedOnCallback::class.java, ::onLoggedOn)
        callbacks.subscribe(LoggedOffCallback::class.java, ::onLoggedOff)
        callbacks.subscribe(LicenseListCallback::class.java, ::onLicenses)
        thread(name = "steam-callbacks", isDaemon = true) {
            while (started.get()) {
                try {
                    callbacks.runWaitCallbacks(500L)
                } catch (_: Throwable) {
                }
            }
        }
        setPhase(SteamPhase.CONNECTING, "Connecting…")
        steam.connect()
    }

    fun usePassword() {
        preferPassword = true
        qr = null
        setPhase(SteamPhase.CREDENTIALS, "Sign in with your Steam account.")
    }

    fun submitPassword(username: String, password: String) {
        val steam = client ?: return
        if (username.isBlank() || password.isBlank()) {
            setPhase(SteamPhase.CREDENTIALS, "Username and password are required.")
            return
        }
        preferPassword = true
        setPhase(SteamPhase.CONNECTING, "Checking the account…")
        worker.execute {
            try {
                val details = AuthSessionDetails()
                details.username = username.trim()
                details.password = password
                details.persistentSession = true
                details.guardData = SteamStore.guardData(appContext)
                details.authenticator = authenticator
                details.deviceFriendlyName = "Winlator Tuning"
                val session = steam.authentication.beginAuthSessionViaCredentials(details).get()
                val poll = session.pollingWaitForResult().get()
                SteamStore.saveSession(
                    appContext,
                    poll.accountName,
                    poll.refreshToken,
                    "",
                    poll.newGuardData
                )
                logOn(poll.accountName, poll.refreshToken)
            } catch (error: Exception) {
                setPhase(SteamPhase.CREDENTIALS, error.message ?: "Sign-in failed.")
            }
        }
    }

    fun submitGuard(code: String) {
        val trimmed = code.trim()
        if (trimmed.isEmpty()) return
        guardCode?.complete(trimmed)
        guardCode = null
        guardHint = "Checking the code…"
        changed()
    }

    fun useFolder(path: String) {
        val trimmed = path.trim()
        if (trimmed.isEmpty()) return
        SteamStore.saveLibraryDir(appContext, trimmed)
        libraryDir = trimmed
        wizard = SteamWizard.GAMES
        refreshInstalled()
        scanCopied(trimmed)
    }

    fun backToFolder() {
        if (busy.get()) return
        wizard = SteamWizard.FOLDER
        changed()
    }

    fun chooseMoreGames() {
        if (busy.get()) return
        wizard = SteamWizard.GAMES
        refreshInstalled()
        libraryDir?.let { scanCopied(it) }
    }

    fun refreshInstalled() {
        if (!::appContext.isInitialized) return
        installedIds = SteamLibrary.installedAppIds(appContext)
        installedLibraries = SteamLibrary.installedLibraries(appContext)
        selectedIds = selectedIds - installedIds
        changed()
    }

    fun toggleGame(appId: Int) {
        selectedIds = if (appId in selectedIds) selectedIds - appId else selectedIds + appId
        changed()
    }

    fun toggleDlc(appId: Int, dlcAppId: Int) {
        val current = disabledDlc[appId].orEmpty()
        val next = if (dlcAppId in current) current - dlcAppId else current + dlcAppId
        disabledDlc = if (next.isEmpty()) disabledDlc - appId else disabledDlc + (appId to next)
        if (::appContext.isInitialized) SteamStore.saveDisabledDlc(appContext, disabledDlc)
        changed()
    }

    fun signOut() {
        SteamStore.clearSession(appContext)
        account = null
        games = emptyList()
        licenses = emptyList()
        libraryRequested = false
        qr = null
        preferPassword = false
        wizard = SteamWizard.FOLDER
        selectedIds = emptySet()
        installedIds = emptySet()
        installedLibraries = emptyMap()
        copiedBytes = emptyMap()
        user?.logOff()
        setPhase(SteamPhase.CONNECTING, "Signing out…")
        worker.execute {
            client?.disconnect()
            try {
                Thread.sleep(500)
            } catch (_: InterruptedException) {
            }
            client?.connect()
        }
    }

    fun beginInstall(usePublishedWithoutAntiCheat: Boolean = false) {
        val steam = client ?: return
        val dir = libraryDir
        val chosen = games.filter { it.appId in selectedIds && it.appId !in installedIds }
            .map { game ->
                if (usePublishedWithoutAntiCheat && game.unprotectedExe.isNotBlank()) {
                    game.copy(launchExe = game.unprotectedExe, launchArgs = game.unprotectedArgs)
                } else {
                    game
                }
            }
        if (dir.isNullOrEmpty() || chosen.isEmpty()) return
        if (!busy.compareAndSet(false, true)) return
        val dlcOff = disabledDlc
        cancelRequested.set(false)
        val generation = downloadGeneration.incrementAndGet()
        wizard = SteamWizard.INSTALL
        installProgress = null
        installingAppId = null
        setPhase(SteamPhase.DOWNLOADING, "Creating the Steam container…")
        worker.execute {
            SteamWifi.hold(appContext)
            var rememberInstalled = false
            val finished = HashSet<Int>()
            try {
                val container = SteamLibrary.prepareContainer(appContext, dir) { note ->
                    status = note
                    changed()
                }
                if (container == null) {
                    wizard = SteamWizard.GAMES
                    setPhase(SteamPhase.LIBRARY, "The Steam container could not be created.")
                    return@execute
                }
                if (!SteamLibrary.placeSteamClient(appContext) { note ->
                        status = note
                        changed()
                    }) {
                    wizard = SteamWizard.GAMES
                    setPhase(SteamPhase.LIBRARY, "The Steam client could not be saved.")
                    return@execute
                }
                if (cancelRequested.get()) {
                    wizard = SteamWizard.GAMES
                    setPhase(SteamPhase.LIBRARY, "Installation cancelled.")
                    return@execute
                }
                // A preallocated file keeps its final size, so a cancelled install
                // would otherwise look complete. Measure again after those are gone.
                SteamLibrary.removeHollowFiles(File(dir))
                copiedBytes = SteamLibrary.copiedBytes(dir, games)
                changed()
                val meter = InstallMeter(chosen.sumOf { game ->
                    val off = dlcOff[game.appId].orEmpty()
                    val selected = game.chosenDepotBytes(off).values.sum()
                    if (selected > 0L) selected else game.chosenBytes(off) ?: 0L
                }) { progress ->
                    installProgress = progress
                    changed()
                }
                for (game in chosen) {
                    installingAppId = game.appId
                    changed()
                    if (cancelRequested.get()) {
                        dropCancelledDownloads(dir, chosen, finished)
                        wizard = SteamWizard.GAMES
                        setPhase(SteamPhase.LIBRARY, "Installation cancelled.")
                        return@execute
                    }
                    val off = dlcOff[game.appId].orEmpty()
                    val expected = game.chosenBytes(off)
                    val copied = (copiedBytes[game.appId] ?: 0L).let { have ->
                        if (expected == null) have else have.coerceAtMost(expected)
                    }
                    val depots = game.chosenDepotBytes(off)
                    if (depots.isEmpty()) {
                        meter.complete(expected ?: 0L)
                    } else if (SteamLibrary.copyCovers(dir, game, copied, expected)) {
                        status = "Using the copied files for ${game.name}…"
                        meter.complete(expected ?: copied)
                    } else {
                        // The folder also holds DLC the user turned off, so it is
                        // not a measure of this selection.
                        meter.begin(depots)
                        downloadGame(steam, game, dir, meter, generation, depots.keys.toList())
                        if (cancelRequested.get()) {
                            dropCancelledDownloads(dir, chosen, finished)
                            wizard = SteamWizard.GAMES
                            setPhase(SteamPhase.LIBRARY, "Installation cancelled.")
                            return@execute
                        }
                        meter.complete(expected ?: copied + meter.written())
                    }
                    status = SteamLibrary.attachDownloadedGame(appContext, game, dir)
                    finished.add(game.appId)
                    changed()
                    SteamEntry.refreshLibrary()
                }
                refreshInstalled()
                // The install record asks Steam over the network. The screen is
                // already done, so that round trip does not hold the button.
                setPhase(SteamPhase.LIBRARY, "Finished. The selected games are in the library.")
                SteamEntry.refreshLibrary()
                rememberInstalled = true
            } catch (error: Exception) {
                if (cancelRequested.get()) {
                    dropCancelledDownloads(dir, chosen, finished)
                    wizard = SteamWizard.GAMES
                    setPhase(SteamPhase.LIBRARY, "Installation cancelled.")
                } else {
                    Log.e(TAG, "install failed", error)
                    wizard = SteamWizard.GAMES
                    setPhase(SteamPhase.LIBRARY, error.message ?: "Install failed.")
                }
            } finally {
                activeDownload = null
                if (rememberInstalled) {
                    val measured = HashMap(copiedBytes)
                    for (game in chosen) {
                        val size = game.chosenBytes(dlcOff[game.appId].orEmpty()) ?: continue
                        measured[game.appId] = size
                    }
                    copiedBytes = measured
                }
                SteamWifi.release()
                busy.set(false)
                changed()
            }
            if (rememberInstalled) {
                for (game in chosen) writeLaunchRecord(game, dlcOff[game.appId].orEmpty())
            }
        }
    }

    private fun dropCancelledDownloads(dir: String, games: List<SteamGame>, finished: Set<Int>) {
        val measured = HashMap(copiedBytes)
        for (game in games) {
            if (game.appId in finished) continue
            SteamLibrary.discardCancelledDownload(appContext, dir, game)
            measured.remove(game.appId)
        }
        copiedBytes = measured
    }

    fun cancelInstall() {
        if (!busy.get() || wizard != SteamWizard.INSTALL) return
        cancelRequested.set(true)
        status = "Cancelling…"
        changed()
    }

    fun beginUninstall(appIds: Set<Int> = selectedIds) {
        val dir = libraryDir ?: return
        val chosen = games.filter { game ->
            game.appId in appIds && (
                game.appId in installedIds ||
                    SteamLibrary.gameFolder(dir, game.installDir)?.isDirectory == true
                )
        }
        if (chosen.isEmpty()) return
        if (!busy.compareAndSet(false, true)) return
        setPhase(SteamPhase.DOWNLOADING, "Uninstalling…")
        worker.execute {
            try {
                val notes = ArrayList<String>()
                for (game in chosen) {
                    status = "Uninstalling ${game.name}…"
                    changed()
                    notes.add(SteamLibrary.uninstallGame(appContext, game, dir))
                }
                refreshInstalled()
                selectedIds = selectedIds - chosen.map { it.appId }.toSet()
                copiedBytes = SteamLibrary.copiedBytes(dir, games)
                setPhase(SteamPhase.LIBRARY, notes.joinToString(" "))
                SteamEntry.refreshLibrary()
            } catch (error: Exception) {
                Log.e(TAG, "uninstall failed", error)
                setPhase(SteamPhase.LIBRARY, error.message ?: "Uninstall failed.")
            } finally {
                busy.set(false)
            }
        }
    }

    private fun downloadGame(
        steam: SteamClient,
        game: SteamGame,
        dir: String,
        meter: InstallMeter,
        generation: Int,
        depots: List<Int>,
    ) {
        val failure = AtomicReference<Throwable?>(null)
        setPhase(SteamPhase.DOWNLOADING, "Checking ${game.name}…")
        // One writer on shared storage: two at once drop chunks there.
        // The app-private folder keeps parallel writes.
        val writers = SteamLibrary.fileWriters(appContext, dir)
        val downloader = DepotDownloader(
            steam, licenses, false, false,
            SteamLibrary.downloadThreads(appContext, dir),
            SteamLibrary.decompressThreads(appContext, dir),
            writers
        )
        try {
            activeDownload = downloader
            downloader.addListener(object : IDownloadListener {
                override fun onItemAdded(item: DownloadItem) {}
                override fun onDownloadStarted(item: DownloadItem) {
                    setPhase(SteamPhase.DOWNLOADING, "Downloading ${game.name}…")
                }
                override fun onDownloadCompleted(item: DownloadItem) {
                    setPhase(SteamPhase.DOWNLOADING, "Creating the shortcut for ${game.name}…")
                }
                override fun onDownloadFailed(item: DownloadItem, error: Throwable) {
                    Log.e(TAG, "download failed", error)
                    failure.set(error)
                }
                override fun onStatusUpdate(message: String) {}
                override fun onFileCompleted(depotId: Int, fileName: String, depotPercentComplete: Float) {
                    // The chunk that finishes a file is not reported on its own.
                    meter.onDepotPercent(depotId, depotPercentComplete)
                }
                override fun onChunkCompleted(
                    depotId: Int,
                    depotPercentComplete: Float,
                    bytesCompressed: Long,
                    bytesUncompressed: Long,
                ) {
                    // The two totals are for this depot, and they already include this chunk.
                    meter.onChunk(depotId, depotPercentComplete, bytesCompressed, bytesUncompressed)
                }
                override fun onDepotCompleted(depotId: Int, compressedBytes: Long, uncompressedBytes: Long) {}
            })
            downloader.add(
                AppItem(
                    appId = game.appId,
                    installToGameNameDirectory = true,
                    installDirectory = dir,
                    branch = "public",
                    os = "windows",
                    osArch = "64",
                    language = "english",
                    depot = depots,
                )
            )
            downloader.finishAdding()
            // close() does not finish this wait, so a cancel would sit on
            // "Cancelling…" until every file write returned.
            val pending = downloader.getCompletion()
            while (!pending.isDone) {
                if (cancelRequested.get()) break
                try {
                    pending.get(200, TimeUnit.MILLISECONDS)
                } catch (_: TimeoutException) {
                }
            }
        } finally {
            activeDownload = null
            val cancelled = cancelRequested.get()
            releaseDownload(downloader) {
                if (!cancelled || downloadGeneration.get() != generation) return@releaseDownload
                SteamLibrary.discardCancelledDownload(appContext, dir, game)
                val measured = HashMap(copiedBytes)
                measured.remove(game.appId)
                copiedBytes = measured
                changed()
            }
        }
        if (cancelRequested.get()) return
        val error = failure.get()
        if (error != null) throw IllegalStateException(error.message ?: "Download failed.", error)
    }

    // Closing waits on in-flight writes. That must not block the install thread or the UI.
    private fun releaseDownload(downloader: DepotDownloader, after: () -> Unit) {
        thread(name = "steam-download-stop", isDaemon = true) {
            runCatching { downloader.close() }
            after()
        }
    }

    private fun onConnected(callback: ConnectedCallback) {
        val token = SteamStore.refreshToken(appContext)
        val name = SteamStore.account(appContext)
        if (!token.isNullOrEmpty() && !name.isNullOrEmpty()) {
            usedStoredToken = true
            logOn(name, token)
            return
        }
        usedStoredToken = false
        if (preferPassword) {
            setPhase(SteamPhase.CREDENTIALS, "Sign in with your Steam account.")
            return
        }
        worker.execute { startQr() }
    }

    private fun startQr() {
        val steam = client ?: return
        try {
            setPhase(SteamPhase.CREDENTIALS, "Scan the code with the Steam app.")
            val details = AuthSessionDetails()
            details.deviceFriendlyName = "Winlator Tuning"
            details.persistentSession = true
            val session = steam.authentication.beginAuthSessionViaQR(details).get()
                ?: throw IllegalStateException("Steam did not return a QR code.")
            session.challengeUrlChanged = IChallengeUrlChanged { auth -> drawQr(auth?.challengeUrl) }
            drawQr(session.challengeUrl)
            val poll = session.pollingWaitForResult().get()
            qr = null
            SteamStore.saveSession(appContext, poll.accountName, poll.refreshToken, "", poll.newGuardData)
            logOn(poll.accountName, poll.refreshToken)
        } catch (error: Exception) {
            if (preferPassword) return
            setPhase(SteamPhase.CREDENTIALS, error.message ?: "The QR code expired. Open Steam again.")
        }
    }

    private fun logOn(name: String, token: String) {
        val details = LogOnDetails()
        details.username = name
        details.accessToken = token
        details.shouldRememberPassword = true
        // Distinct from a desktop client on the same network, so this login does not kick it.
        details.loginID = 24011
        user?.logOn(details)
    }

    private fun onDisconnected(callback: DisconnectedCallback) {
        if (!started.get() || callback.isUserInitiated) return
        setPhase(SteamPhase.CONNECTING, "Connecting…")
        worker.execute {
            try {
                Thread.sleep(1500)
            } catch (_: InterruptedException) {
            }
            client?.connect()
        }
    }

    private fun onLoggedOn(callback: LoggedOnCallback) {
        if (callback.result != EResult.OK) {
            if (usedStoredToken) {
                SteamStore.clearSession(appContext)
                usedStoredToken = false
                worker.execute { startQr() }
                return
            }
            setPhase(SteamPhase.FAILED, "Steam rejected the login (${callback.result}).")
            return
        }
        account = SteamStore.account(appContext)
        val steamId = callback.clientSteamID?.convertToUInt64()?.toString().orEmpty()
        val name = account
        val token = SteamStore.refreshToken(appContext)
        if (!name.isNullOrEmpty() && !token.isNullOrEmpty()) {
            SteamStore.saveSession(appContext, name, token, steamId, SteamStore.guardData(appContext))
        }
        qr = null
        guardHint = null
        libraryRequested = false
        if (wizard == SteamWizard.INSTALL && !busy.get()) {
            wizard = SteamWizard.FOLDER
            selectedIds = emptySet()
        }
        setPhase(SteamPhase.LIBRARY, if (games.isEmpty()) "Reading the library…" else "")
    }

    private fun onLoggedOff(callback: LoggedOffCallback) {
        if (phase != SteamPhase.CONNECTING) {
            setPhase(SteamPhase.CREDENTIALS, "The session was closed.")
        }
    }

    private fun onLicenses(callback: LicenseListCallback) {
        if (callback.result != EResult.OK) {
            setPhase(SteamPhase.LIBRARY, "Could not read the licenses.")
            return
        }
        licenses = callback.licenseList ?: emptyList()
        if (libraryRequested) return
        libraryRequested = true
        worker.execute { loadLibrary() }
    }

    private fun loadLibrary() {
        val steamApps = apps ?: return
        try {
            val appIds = SteamGameUpdate.licensedAppIds(steamApps, licenses)
            ownedAppIds = appIds
            val gamesFound = ArrayList<SteamGame>()
            for (chunk in appIds.chunked(80)) {
                val requests = chunk.map { PICSRequest(it) }
                val result = steamApps.picsGetProductInfo(requests, emptyList(), false).toFuture().get()
                for (callback in result.results) {
                    for ((id, product) in callback.apps) {
                        val common = product.keyValues["common"]
                        val type = common["type"].asString().orEmpty()
                        if (!type.equals("Game", ignoreCase = true)) continue
                        val name = common["name"].asString()?.takeIf { it.isNotBlank() } ?: continue
                        val config = product.keyValues["config"]
                        val launch = windowsLaunch(config)
                        val withoutAntiCheat = publishedWithoutAntiCheat(config)
                        val antiCheatLocked = withoutAntiCheat.first.isEmpty() &&
                            mentionsEasyAntiCheat(product.keyValues)
                        val depots = product.keyValues["depots"]
                        val pins = windowsDepots(depots, appIds)
                        val base = pins.filter { it.dlcAppId == 0 }
                        val dlcs = pins.filter { it.dlcAppId > 0 }
                            .groupBy { it.dlcAppId }
                            .map { (dlcId, group) ->
                                val label = group.firstOrNull { it.name.isNotBlank() }?.name ?: "DLC $dlcId"
                                SteamDlc(dlcId, label, group.sumOf { it.size }, group.map { it.id })
                            }
                            .sortedBy { it.name.lowercase() }
                        val installBytes = (base.sumOf { it.size } + dlcs.sumOf { it.installBytes }).takeIf { it > 0L }
                        val installDir = installDirName(depots, product.keyValues["config"])
                        val iconHash = common["icon"].asString().orEmpty()
                        gamesFound.add(SteamGame(
                            id, name, launch.first, launch.second, installBytes, installDir, iconHash,
                            dlcs, base.map { it.id }, pins.associate { it.id to it.size },
                            withoutAntiCheat.first, withoutAntiCheat.second,
                            antiCheatLocked,
                        ))
                    }
                }
                if (gamesFound.size >= 250) break
            }
            val named = applyDlcNames(steamApps, gamesFound)
            games = named.distinctBy { it.appId }.sortedBy { it.name.lowercase() }
            copiedBytes = libraryDir?.let { SteamLibrary.copiedBytes(it, games) } ?: emptyMap()
            setPhase(SteamPhase.LIBRARY, if (games.isEmpty()) "No Windows games were found." else "")
        } catch (error: Exception) {
            setPhase(SteamPhase.LIBRARY, error.message ?: "Could not read the library.")
        }
    }

    // Steam's launch entry is the executable and the working directory. The largest
    // exe in the depot can be a server tool, and starting that reports a missing path.
    private fun windowsLaunch(config: KeyValue): Pair<String, String> {
        val entries = windowsLaunches(config)
        val preferred = entries.firstOrNull { it.type.isEmpty() || it.type == "default" || it.type == "none" }
            ?: entries.firstOrNull()
        return (preferred?.exe ?: "") to (preferred?.args ?: "")
    }

    // Only an entry Steam itself describes as anti-cheat disabled. Other games
    // keep the normal launcher.
    // Product info that names the anti-cheat. A launcher that hides the name,
    // such as a custom exe with no mention in the app record, is not flagged.
    private fun mentionsEasyAntiCheat(root: KeyValue): Boolean {
        val pending = ArrayDeque<KeyValue>()
        pending.add(root)
        var seen = 0
        while (pending.isNotEmpty() && seen < 4000) {
            val node = pending.removeFirst()
            seen++
            val text = (node.name.orEmpty() + " " + node.asString().orEmpty()).lowercase()
            if (text.contains("easyanticheat") || text.contains("easy anti-cheat") ||
                text.contains("easy anti cheat") || text.contains("start_protected_game")
            ) return true
            pending.addAll(node.children)
        }
        return false
    }

    private fun publishedWithoutAntiCheat(config: KeyValue): Pair<String, String> {
        val entry = windowsLaunches(config).firstOrNull { launch ->
            val text = launch.description.lowercase()
            text.contains("anti-cheat disabled") || text.contains("anticheat disabled")
        } ?: return "" to ""
        return entry.exe to entry.args
    }

    private fun windowsLaunches(config: KeyValue): List<WindowsLaunch> {
        val found = ArrayList<WindowsLaunch>()
        for (entry in config["launch"].children) {
            val executable = entry["executable"].asString()?.trim().orEmpty()
            if (executable.isEmpty()) continue
            val os = entry["config"]["oslist"].asString()?.lowercase().orEmpty()
            if (os.isNotEmpty() && !os.contains("windows")) continue
            if (!entry["config"]["betakey"].asString().isNullOrBlank()) continue
            found.add(WindowsLaunch(
                executable,
                entry["arguments"].asString()?.trim().orEmpty(),
                entry["description"].asString()?.trim().orEmpty(),
                entry["type"].asString()?.lowercase().orEmpty(),
            ))
        }
        return found
    }

    private data class WindowsLaunch(
        val exe: String,
        val args: String,
        val description: String,
        val type: String,
    )

    private fun scanCopied(dir: String) {
        val snapshot = games
        if (snapshot.isEmpty()) return
        worker.execute {
            copiedBytes = SteamLibrary.copiedBytes(dir, snapshot)
            changed()
        }
    }

    // The game reads this record as its installed build. Writing it here keeps a
    // copied folder from being downloaded again the next time the game starts.
    private fun writeLaunchRecord(game: SteamGame, disabled: Set<Int>) {
        val steamApps = apps ?: return
        val record = File(SteamLibrary.prepareClient(appContext), "steamapps/appmanifest_${game.appId}.acf")
        try {
            SteamGameUpdate.writeLaunchRecord(
                steamApps, game.appId, record, SteamStore.steamId(appContext), ownedAppIds, disabled,
            )
        } catch (error: Exception) {
            Log.w(TAG, "Could not write the install record for ${game.appId}", error)
        }
    }

    private fun applyDlcNames(steamApps: SteamApps, games: List<SteamGame>): List<SteamGame> {
        val wanted = games.flatMap { it.dlcs.map { dlc -> dlc.appId } }.toSet()
        if (wanted.isEmpty()) return games
        val names = HashMap<Int, String>()
        try {
            for (chunk in wanted.chunked(80)) {
                val result = steamApps.picsGetProductInfo(chunk.map { PICSRequest(it) }, emptyList(), false)
                    .toFuture().get(40, TimeUnit.SECONDS)
                for (callback in result.results) {
                    for ((id, product) in callback.apps) {
                        val name = product.keyValues["common"]["name"].asString()?.trim().orEmpty()
                        if (name.isNotEmpty()) names[id] = name
                    }
                }
            }
        } catch (error: Exception) {
            Log.w(TAG, "Could not read DLC names", error)
        }
        if (names.isEmpty()) return games
        return games.map { game ->
            game.copy(dlcs = game.dlcs.map { dlc -> names[dlc.appId]?.let { dlc.copy(name = it) } ?: dlc })
        }
    }

    private fun drawQr(url: String?) {
        if (url.isNullOrEmpty()) return
        val matrix = QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, 512, 512)
        val bitmap = Bitmap.createBitmap(matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
        for (x in 0 until matrix.width) {
            for (y in 0 until matrix.height) {
                bitmap.setPixel(x, y, if (matrix.get(x, y)) Color.BLACK else Color.WHITE)
            }
        }
        qr = bitmap
        changed()
    }

    private fun setPhase(next: SteamPhase, message: String) {
        phase = next
        status = message
        if (next != SteamPhase.DOWNLOADING) {
            installProgress = null
            installingAppId = null
        }
        changed()
    }

    // Chunk callbacks arrive on several write threads. Only depots the user
    // left checked are counted, and their catalog size is the whole bar.
    private class InstallMeter(
        private val total: Long,
        private val onProgress: (InstallProgress) -> Unit,
    ) {
        private var accounted = 0L
        private var open = true
        private var allowed = emptyMap<Int, Long>()
        private val percent = HashMap<Int, Float>()
        private val compressed = HashMap<Int, Long>()
        private val uncompressed = HashMap<Int, Long>()
        private var markNanos = System.nanoTime()
        private var markCompressed = 0L
        private var speedCompressed = -1L
        private var lastPublish = 0L

        fun written(): Long = synchronized(this) { uncompressed.values.sum() }

        fun begin(depots: Map<Int, Long>) = synchronized(this) {
            open = true
            allowed = depots
            percent.clear()
            compressed.clear()
            uncompressed.clear()
            markNanos = System.nanoTime()
            markCompressed = 0L
            publish(force = true)
        }

        fun complete(gameBytes: Long) = synchronized(this) {
            open = false
            accounted += gameBytes.coerceAtLeast(0L)
            allowed = emptyMap()
            percent.clear()
            compressed.clear()
            uncompressed.clear()
            publish(force = true)
        }

        fun onDepotPercent(depotId: Int, reported: Float) = synchronized(this) {
            notePercent(depotId, reported)
            publish(force = false)
        }

        fun onChunk(depotId: Int, reported: Float, depotCompressed: Long, depotUncompressed: Long) = synchronized(this) {
            if (!notePercent(depotId, reported)) return
            if (depotCompressed > 0L) compressed[depotId] = depotCompressed
            if (depotUncompressed > 0L) uncompressed[depotId] = depotUncompressed
            val comp = compressed.values.sum()
            val elapsed = System.nanoTime() - markNanos
            if (elapsed >= 1_000_000_000L) {
                val seconds = elapsed / 1_000_000_000.0
                val instant = ((comp - markCompressed) / seconds).toLong().coerceAtLeast(0L)
                // Chunks finish in bursts after decompression. A short average is the
                // download rate, and it does not add the installed size.
                speedCompressed = if (speedCompressed < 0L) instant else (speedCompressed * 4 + instant) / 5
                markNanos = System.nanoTime()
                markCompressed = comp
            }
            publish(force = false)
        }

        // Returns false when this depot is outside the selection.
        private fun notePercent(depotId: Int, reported: Float): Boolean {
            if (allowed.isNotEmpty() && depotId !in allowed) return false
            val fraction = when {
                reported <= 0f -> return true
                reported <= 1f -> reported
                reported <= 100f -> reported / 100f
                else -> return true
            }
            val known = percent[depotId] ?: 0f
            if (fraction > known) percent[depotId] = fraction
            return true
        }

        private fun selectedDone(): Long {
            var done = 0L
            for ((id, known) in allowed) {
                val pct = percent[id] ?: 0f
                val unc = uncompressed[id] ?: 0L
                done += if (known > 0L && pct > 0f) {
                    (known.toDouble() * pct.toDouble()).toLong().coerceIn(0L, known)
                } else {
                    unc.coerceAtMost(if (known > 0L) known else unc)
                }
            }
            return done
        }

        private fun publish(force: Boolean) {
            val now = System.currentTimeMillis()
            if (!force && now - lastPublish < 250L) return
            lastPublish = now
            val comp = compressed.values.sum()
            val unc = uncompressed.values.sum()
            val done = accounted + selectedDone()
            var fraction = if (total > 0L) (done.toFloat() / total.toFloat()).coerceIn(0f, 1f) else null
            if (open && fraction != null && fraction > 0.99f) fraction = 0.99f
            val remain = (total - done).coerceAtLeast(0L)
            // The bar is the selected install size. Time left follows the download
            // rate, scaled by how much smaller the compressed bytes are.
            val eta = if (fraction != null && speedCompressed > 0L && remain > 0L && unc > 0L) {
                val remainCompressed = (remain.toDouble() * comp.toDouble() / unc.toDouble()).toLong()
                if (remainCompressed > 0L) remainCompressed * 1000L / speedCompressed else -1L
            } else {
                -1L
            }
            val shown = if (fraction != null && total > 0L) (fraction * total).toLong() else done
            onProgress(InstallProgress(fraction, speedCompressed, eta, shown, total))
        }
    }

    private fun changed() {
        val copy = synchronized(listeners) { listeners.toList() }
        main.post { copy.forEach { it.invoke() } }
    }

    private class UiAuthenticator : IAuthenticator {
        lateinit var ask: (String) -> CompletableFuture<String>
        lateinit var confirm: () -> Unit

        override fun getDeviceCode(previousCodeWasIncorrect: Boolean): CompletableFuture<String> {
            return ask(if (previousCodeWasIncorrect) "That code was rejected. Try again." else "Enter the Steam Guard code.")
        }

        override fun getEmailCode(email: String?, previousCodeWasIncorrect: Boolean): CompletableFuture<String> {
            val target = email?.ifBlank { null } ?: "your email"
            return ask(if (previousCodeWasIncorrect) "That code was rejected." else "Enter the code sent to $target.")
        }

        override fun acceptDeviceConfirmation(): CompletableFuture<Boolean> {
            confirm()
            return CompletableFuture.completedFuture(true)
        }
    }
}
