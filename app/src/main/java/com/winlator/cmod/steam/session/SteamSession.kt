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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

data class SteamGame(
    val appId: Int,
    val name: String,
    val launchExe: String = "",
    val launchArgs: String = "",
    // Uncompressed public-branch size for the depots this installer would fetch.
    val installBytes: Long? = null,
    // Folder name Steam publishes for this app, directly under the chosen library.
    val installDir: String = "",
)

enum class SteamPhase {
    CONNECTING, CREDENTIALS, GUARD, LIBRARY, DOWNLOADING, FAILED
}

enum class SteamWizard {
    FOLDER, GAMES, INSTALL
}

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
    // Bytes already in <library>/<installDir> for each app. The list uses this
    // against the published depot size. The download still checks each file.
    @Volatile var copiedBytes: Map<Int, Long> = emptyMap()
        private set

    private val main = Handler(Looper.getMainLooper())
    private val listeners = LinkedHashSet<() -> Unit>()
    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "steam-worker").apply { isDaemon = true }
    }
    private val authenticator = UiAuthenticator()
    private val started = AtomicBoolean(false)
    private val busy = AtomicBoolean(false)
    @Volatile private var guardCode: CompletableFuture<String>? = null

    private lateinit var appContext: Context
    private var client: SteamClient? = null
    private var user: SteamUser? = null
    private var apps: SteamApps? = null
    private var manager: CallbackManager? = null
    private var licenses: List<License> = emptyList()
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
        val steam = SteamClient()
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
        selectedIds = selectedIds - installedIds
        changed()
    }

    fun toggleGame(appId: Int) {
        selectedIds = if (appId in selectedIds) selectedIds - appId else selectedIds + appId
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

    fun beginInstall() {
        val steam = client ?: return
        val dir = libraryDir
        val chosen = games.filter { it.appId in selectedIds && it.appId !in installedIds }
        if (dir.isNullOrEmpty() || chosen.isEmpty()) return
        if (!busy.compareAndSet(false, true)) return
        wizard = SteamWizard.INSTALL
        setPhase(SteamPhase.DOWNLOADING, "Creating the Steam container…")
        worker.execute {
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
                if (!SteamLibrary.placeSteamClient(dir) { note ->
                        status = note
                        changed()
                    }) {
                    wizard = SteamWizard.GAMES
                    setPhase(SteamPhase.LIBRARY, "The Steam client could not be saved.")
                    return@execute
                }
                for (game in chosen) {
                    if (SteamLibrary.copyCovers(dir, game, copiedBytes[game.appId] ?: 0L)) {
                        status = "Using the copied files for ${game.name}…"
                        changed()
                    } else {
                        downloadGame(steam, game, dir)
                    }
                    status = SteamLibrary.attachDownloadedGame(appContext, game, dir)
                    changed()
                    writeLaunchRecord(game, dir)
                    SteamEntry.refreshLibrary()
                }
                installedIds = SteamLibrary.installedAppIds(appContext)
                setPhase(SteamPhase.LIBRARY, "Finished. The selected games are in the library.")
                SteamEntry.refreshLibrary()
            } catch (error: Exception) {
                Log.e(TAG, "install failed", error)
                wizard = SteamWizard.GAMES
                setPhase(SteamPhase.LIBRARY, error.message ?: "Install failed.")
            } finally {
                busy.set(false)
            }
        }
    }

    fun beginUninstall(appIds: Set<Int> = selectedIds) {
        val dir = libraryDir ?: return
        val chosen = games.filter { it.appId in appIds && it.appId in installedIds }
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
                installedIds = SteamLibrary.installedAppIds(appContext)
                selectedIds = selectedIds - chosen.map { it.appId }.toSet()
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

    private fun downloadGame(steam: SteamClient, game: SteamGame, dir: String) {
        val failure = AtomicReference<Throwable?>(null)
        setPhase(SteamPhase.DOWNLOADING, "Checking ${game.name}…")
        // A failed write is still counted as finished, so an empty file of the
        // right size would be skipped on the next run. Remove those first.
        SteamLibrary.removeHollowFiles(File(dir))
        // One writer on shared storage: two at once drop chunks there.
        // The app-private folder keeps parallel writes.
        val writers = SteamLibrary.fileWriters(appContext, dir)
        DepotDownloader(steam, licenses, false, false, 8, 4, writers).use { downloader ->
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
                override fun onStatusUpdate(message: String) {
                    if (phase == SteamPhase.DOWNLOADING) {
                        status = message
                        changed()
                    }
                }
                override fun onFileCompleted(depotId: Int, fileName: String, depotPercentComplete: Float) {
                    val percent = (depotPercentComplete * 100f).toInt().coerceIn(0, 100)
                    status = "${game.name}: $percent%"
                    changed()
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
                )
            )
            downloader.finishAdding()
            downloader.awaitCompletion()
        }
        val error = failure.get()
        if (error != null) throw IllegalStateException(error.message ?: "Download failed.", error)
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
            val packageRequests = licenses.take(400).map { PICSRequest(it.packageID, it.accessToken) }
            val appIds = LinkedHashSet<Int>()
            for (chunk in packageRequests.chunked(40)) {
                val result = steamApps.picsGetProductInfo(emptyList(), chunk, false).toFuture().get()
                for (callback in result.results) {
                    for (product in callback.packages.values) {
                        collectAppIds(product.keyValues, appIds)
                    }
                }
            }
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
                        val launch = windowsLaunch(product.keyValues["config"])
                        val depots = product.keyValues["depots"]
                        val installBytes = installBytes(depots)
                        val installDir = installDirName(depots, product.keyValues["config"])
                        gamesFound.add(SteamGame(id, name, launch.first, launch.second, installBytes, installDir))
                    }
                }
                if (gamesFound.size >= 250) break
            }
            games = gamesFound.distinctBy { it.appId }.sortedBy { it.name.lowercase() }
            copiedBytes = libraryDir?.let { SteamLibrary.copiedBytes(it, games) } ?: emptyMap()
            setPhase(SteamPhase.LIBRARY, if (games.isEmpty()) "No Windows games were found." else "")
        } catch (error: Exception) {
            setPhase(SteamPhase.LIBRARY, error.message ?: "Could not read the library.")
        }
    }

    // Steam's launch entry is the executable and the working directory. The largest
    // exe in the depot can be a server tool, and starting that reports a missing path.
    private fun windowsLaunch(config: KeyValue): Pair<String, String> {
        var fallbackExe = ""
        var fallbackArgs = ""
        for (entry in config["launch"].children) {
            val executable = entry["executable"].asString()?.trim().orEmpty()
            if (executable.isEmpty()) continue
            val os = entry["config"]["oslist"].asString()?.lowercase().orEmpty()
            if (os.isNotEmpty() && !os.contains("windows")) continue
            if (!entry["config"]["betakey"].asString().isNullOrBlank()) continue
            val args = entry["arguments"].asString()?.trim().orEmpty()
            val type = entry["type"].asString()?.lowercase().orEmpty()
            if (type.isEmpty() || type == "default" || type == "none") return executable to args
            if (fallbackExe.isEmpty()) {
                fallbackExe = executable
                fallbackArgs = args
            }
        }
        return fallbackExe to fallbackArgs
    }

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
    private fun writeLaunchRecord(game: SteamGame, library: String) {
        val steamApps = apps ?: return
        val record = File(library, ".steam/client/steamapps/appmanifest_${game.appId}.acf")
        try {
            SteamGameUpdate.writeLaunchRecord(steamApps, game.appId, record, SteamStore.steamId(appContext))
        } catch (error: Exception) {
            Log.w(TAG, "Could not write the install record for ${game.appId}", error)
        }
    }

    private fun installBytes(depots: KeyValue): Long? {
        val pins = windowsDepots(depots)
        if (pins.isEmpty()) return null
        val total = pins.sumOf { it.size }
        return total.takeIf { it > 0L }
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
        changed()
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
