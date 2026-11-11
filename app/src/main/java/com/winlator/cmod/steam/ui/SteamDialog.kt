package com.winlator.cmod.steam.ui

import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.StatFs
import android.text.format.Formatter
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.unit.dp
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.winlator.cmod.R
import com.winlator.cmod.steam.core.SteamStore
import com.winlator.cmod.steam.library.SteamLibrary
import com.winlator.cmod.steam.session.InstallProgress
import com.winlator.cmod.steam.session.SteamPhase
import com.winlator.cmod.steam.session.SteamSession
import com.winlator.cmod.steam.session.SteamWizard
import com.winlator.cmod.ui.theme.WinZTheme

internal object SteamDialog {
    fun show(activity: ComponentActivity) {
        val dialog = ComponentDialog(activity, R.style.ContentDialog_Dark)
        val composeView = ComposeView(activity).apply {
            setContent {
                WinZTheme { SteamScreen(onClose = dialog::dismiss) }
            }
        }
        dialog.setContentView(composeView)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(AndroidColor.TRANSPARENT))
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            attributes = attributes.apply { dimAmount = 0.76f }
        }
        dialog.setOnShowListener {
            dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        dialog.setOnDismissListener { SteamEntry.refreshLibrary() }
        dialog.show()
    }
}

@Composable
private fun SteamScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    var revision by remember { mutableIntStateOf(0) }
    DisposableEffect(Unit) {
        SteamSession.open(context)
        val stop = SteamSession.listen { revision++ }
        onDispose(stop)
    }
    val phase = SteamSession.phase
    val status = SteamSession.status
    val account = SteamSession.account
    val qr = SteamSession.qr
    val games = SteamSession.games
    val libraryDir = SteamSession.libraryDir
    val wizard = SteamSession.wizard
    val selectedIds = SteamSession.selectedIds
    val installedIds = SteamSession.installedIds
    val installedLibraries = SteamSession.installedLibraries
    val copiedBytes = SteamSession.copiedBytes
    val disabledDlc = SteamSession.disabledDlc
    val installProgress = SteamSession.installProgress
    val installingAppId = SteamSession.installingAppId
    // revision is the signal that the session published a new snapshot
    revision.let { }

    val landscape = LocalConfiguration.current.screenWidthDp > LocalConfiguration.current.screenHeightDp
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    painterResource(R.drawable.steam_ic_steam),
                    "Steam",
                    modifier = Modifier.size(if (landscape) 36.dp else 22.dp),
                    tint = Color.Unspecified
                )
                Text(
                    "Steam",
                    modifier = Modifier.padding(start = 10.dp),
                    style = if (landscape) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Medium
                )
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onClose) { Text("Close") }
            }
            if (status.isNotBlank()) {
                Text(status, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
            when (phase) {
                SteamPhase.CONNECTING -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                        Text(
                            if (account.isNullOrEmpty()) " " else "  $account",
                            modifier = Modifier.padding(start = 12.dp)
                        )
                    }
                }
                SteamPhase.CREDENTIALS -> Credentials(qr)
                SteamPhase.GUARD -> Guard()
                SteamPhase.LIBRARY, SteamPhase.DOWNLOADING -> Wizard(
                    libraryDir, games, account, phase, wizard, selectedIds, installedIds,
                    installedLibraries, copiedBytes, disabledDlc, installProgress, installingAppId
                )
                SteamPhase.FAILED -> {
                    Text("Open Steam again to retry.")
                    OutlinedButton(onClick = { SteamSession.signOut() }) { Text("Retry") }
                }
            }
            }
        }
    }
}

@Composable
private fun Credentials(qr: android.graphics.Bitmap?) {
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val landscape = LocalConfiguration.current.screenWidthDp > LocalConfiguration.current.screenHeightDp
    val form: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier) {
            Text("Sign in with your Steam password or the QR code.")
            Spacer(Modifier.height(4.dp))
            Text("Keep the Steam Guard authenticator handy.")
            Spacer(Modifier.height(4.dp))
            Text(
                "Winlator Tuning does not store passwords.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(username, { username = it }, Modifier.fillMaxWidth(), label = { Text("Username") }, singleLine = true)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                password,
                { password = it },
                Modifier.fillMaxWidth(),
                label = { Text("Password") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
            )
            Spacer(Modifier.height(12.dp))
            Button(onClick = { SteamSession.submitPassword(username, password) }, enabled = username.isNotBlank() && password.isNotBlank()) {
                Text("Sign in")
            }
        }
    }
    if (landscape && qr != null) {
        Row(
            Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            form(Modifier.weight(1f).verticalScroll(rememberScrollState()))
            Spacer(Modifier.size(28.dp))
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Image(qr.asImageBitmap(), "Steam QR code", Modifier.size(220.dp))
                Spacer(Modifier.height(8.dp))
                Text("Scan it with the Steam app.", style = MaterialTheme.typography.bodyMedium)
            }
        }
    } else {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            form(Modifier.fillMaxWidth().widthIn(max = 420.dp))
            if (qr != null) {
                Spacer(Modifier.height(20.dp))
                Image(qr.asImageBitmap(), "Steam QR code", Modifier.size(160.dp))
                Spacer(Modifier.height(8.dp))
                Text(
                    "Scan it with the Steam app.",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
    }
}

@Composable
private fun Guard() {
    var code by remember { mutableStateOf("") }
    Column(Modifier.widthIn(max = 420.dp)) {
        Text(SteamSession.guardHint ?: "Confirm the login in the Steam app, or enter the code.")
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(code, { code = it }, Modifier.fillMaxWidth(), label = { Text("Code") }, singleLine = true)
        Spacer(Modifier.height(12.dp))
        Button(onClick = { SteamSession.submitGuard(code) }, enabled = code.isNotBlank()) { Text("Confirm") }
    }
}

@Composable
private fun Wizard(
    libraryDir: String?,
    games: List<com.winlator.cmod.steam.session.SteamGame>,
    account: String?,
    phase: SteamPhase,
    wizard: SteamWizard,
    selectedIds: Set<Int>,
    installedIds: Set<Int>,
    installedLibraries: Map<Int, String>,
    copiedBytes: Map<Int, Long>,
    disabledDlc: Map<Int, Set<Int>>,
    installProgress: InstallProgress?,
    installingAppId: Int?,
) {
    when (wizard) {
        SteamWizard.FOLDER -> FolderStep(libraryDir, account)
        SteamWizard.GAMES -> GamesStep(
            libraryDir, games, selectedIds, installedIds, installedLibraries, copiedBytes, disabledDlc, phase,
        )
        SteamWizard.INSTALL -> InstallStep(phase, installProgress, games, installingAppId)
    }
}

@Composable
private fun FolderStep(libraryDir: String?, account: String?) {
    val context = LocalContext.current
    val privatePath = SteamLibrary.privateLibrary(context).absolutePath
    val usingPrivate = libraryDir?.trimEnd('/') == privatePath.trimEnd('/')
    var privateFolder by remember(libraryDir) { mutableStateOf(usingPrivate) }
    var typedPath by remember(libraryDir) { mutableStateOf(if (usingPrivate) "" else libraryDir ?: "") }
    var effort by remember { mutableStateOf(SteamLibrary.downloadEffort(context)) }
    val chosenPath = if (privateFolder) privatePath else typedPath
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(account ?: "Games folder", fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            TextButton(onClick = { SteamSession.signOut() }) { Text("Sign out") }
        }
        Spacer(Modifier.height(8.dp))
        Text("Choose where the games are stored. The Steam client stays in the private folder.")
        Spacer(Modifier.height(8.dp))
        FolderChoice(
            selected = !privateFolder,
            title = "Shared folder",
            detail = "Slower writes. Available over USB.",
            onSelect = { privateFolder = false },
        )
        if (!privateFolder) {
            OutlinedTextField(
                typedPath,
                { typedPath = it },
                Modifier.fillMaxWidth(),
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                keyboardActions = KeyboardActions(onNext = { SteamSession.useFolder(typedPath) })
            )
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = {
                context.startActivity(android.content.Intent(context, SteamDirectoryActivity::class.java))
            }) { Text("Choose") }
        }
        Spacer(Modifier.height(12.dp))
        FolderChoice(
            selected = privateFolder,
            title = "Private folder",
            detail = "Faster writes. Not available over USB.",
            onSelect = { privateFolder = true },
        )
        if (privateFolder) {
            Spacer(Modifier.height(8.dp))
            Text("Download performance", style = MaterialTheme.typography.bodyMedium)
            FolderChoice(
                selected = effort == SteamLibrary.DownloadEffort.LIGHT,
                title = "Low",
                detail = "Uses little performance. The download is slower.",
                onSelect = { effort = SteamLibrary.DownloadEffort.LIGHT },
            )
            FolderChoice(
                selected = effort == SteamLibrary.DownloadEffort.NORMAL,
                title = "Medium",
                detail = "Uses medium performance.",
                onSelect = { effort = SteamLibrary.DownloadEffort.NORMAL },
            )
            FolderChoice(
                selected = effort == SteamLibrary.DownloadEffort.HIGH,
                title = "High",
                detail = "Uses more performance. Faster when the connection keeps up.",
                onSelect = { effort = SteamLibrary.DownloadEffort.HIGH },
            )
            FolderChoice(
                selected = effort == SteamLibrary.DownloadEffort.MAXIMUM,
                title = "Maximum",
                detail = "Uses the most performance this phone can give.",
                onSelect = { effort = SteamLibrary.DownloadEffort.MAXIMUM },
            )
        }
        val free = freeBytes(chosenPath)
        if (free != null) {
            Spacer(Modifier.height(8.dp))
            Text("${formatBytes(context, free)} free", style = MaterialTheme.typography.bodyMedium)
        }
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = {
                if (privateFolder) SteamLibrary.privateLibrary(context).mkdirs()
                SteamStore.saveDownloadEffort(context, effort.name)
                SteamSession.useFolder(chosenPath)
            },
            enabled = chosenPath.isNotBlank()
        ) { Text("Next") }
    }
}

@Composable
private fun FolderChoice(selected: Boolean, title: String, detail: String, onSelect: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onSelect),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onSelect)
        Column(Modifier.padding(start = 4.dp)) {
            Text(title)
            Text(detail, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun GamesStep(
    libraryDir: String?,
    games: List<com.winlator.cmod.steam.session.SteamGame>,
    selected: Set<Int>,
    installed: Set<Int>,
    installedLibraries: Map<Int, String>,
    copiedBytes: Map<Int, Long>,
    disabledDlc: Map<Int, Set<Int>>,
    phase: SteamPhase
) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var pendingUninstall by remember { mutableStateOf<com.winlator.cmod.steam.session.SteamGame?>(null) }
    DisposableEffect(Unit) {
        SteamSession.refreshInstalled()
        onDispose { }
    }
    val busy = phase == SteamPhase.DOWNLOADING
    val picking = games.filter { it.appId in selected && it.appId !in installed }
    var askAntiCheat by remember { mutableStateOf(false) }
    var warnLockedAntiCheat by remember { mutableStateOf(false) }
    val withoutAntiCheat = picking.filter { it.unprotectedExe.isNotBlank() }
    val lockedAntiCheat = picking.filter { it.antiCheatLocked }
    val selectedBytes = picking.sumOf { it.chosenBytes(disabledDlc[it.appId].orEmpty()) ?: 0L }
    val unknownSizes = picking.count { it.installBytes == null }
    val free = freeBytes(libraryDir)
    val overCapacity = free != null && selectedBytes > free
    val selectedNew = picking.isNotEmpty() && !overCapacity
    pendingUninstall?.let { game ->
        AlertDialog(
            onDismissRequest = { pendingUninstall = null },
            title = { Text("Uninstall") },
            text = { Text("Uninstall ${game.name}? Its files and shortcut will be removed.") },
            confirmButton = {
                TextButton(onClick = {
                    pendingUninstall = null
                    SteamSession.beginUninstall(setOf(game.appId))
                }) { Text("Uninstall") }
            },
            dismissButton = {
                TextButton(onClick = { pendingUninstall = null }) { Text("Cancel") }
            }
        )
    }
    Column(Modifier.fillMaxSize()) {
        Text("Select Games to Install or Uninstall.")
        Spacer(Modifier.height(4.dp))
        Text(
            storageSummary(context, free, selectedBytes, picking.isNotEmpty(), unknownSizes),
            color = if (overCapacity) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.bodyMedium
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Search") }, singleLine = true)
        Spacer(Modifier.height(8.dp))
        val shown = games.filter { query.isBlank() || it.name.contains(query, ignoreCase = true) }
        LazyColumn(Modifier.weight(1f)) {
            items(shown, key = { it.appId }) { game ->
                val alreadyInstalled = game.appId in installed
                val off = disabledDlc[game.appId].orEmpty()
                Column(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = game.appId in selected && !alreadyInstalled,
                            enabled = !busy && !alreadyInstalled,
                            onCheckedChange = { if (!alreadyInstalled) SteamSession.toggleGame(game.appId) }
                        )
                        GameCapsule(game, Modifier.padding(end = 8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(game.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (alreadyInstalled) {
                                val place = installedLibraries[game.appId]
                                if (!place.isNullOrBlank()) {
                                    Text(
                                        if (SteamLibrary.isPrivateLibrary(context, place)) "Private" else place,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                        val copied = copiedBytes[game.appId] ?: 0L
                        val chosen = game.chosenBytes(off)
                        val remain = chosen?.let { (it - copied).coerceAtLeast(0L) }
                        if (copied > 0L && !alreadyInstalled) {
                            Text(
                                if (remain == 0L) "Copied" else "Partial",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(horizontal = 8.dp)
                            )
                        }
                        val shownSize = when {
                            remain == null -> null
                            copied > 0L && remain == 0L -> null
                            else -> remain
                        }
                        shownSize?.let { bytes ->
                            Text(
                                formatBytes(context, bytes),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(horizontal = 8.dp)
                            )
                        }
                        if (alreadyInstalled) {
                            Text("Installed", style = MaterialTheme.typography.bodySmall)
                        }
                        if (alreadyInstalled || copied > 0L) {
                            TextButton(
                                onClick = { pendingUninstall = game },
                                enabled = !busy
                            ) { Text("Uninstall") }
                        }
                    }
                    if (game.appId in selected && !alreadyInstalled) {
                        game.dlcs.forEach { dlc ->
                            Row(
                                Modifier.fillMaxWidth().padding(start = 36.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = dlc.appId !in off,
                                    enabled = !busy,
                                    onCheckedChange = { SteamSession.toggleDlc(game.appId, dlc.appId) }
                                )
                                Text(
                                    dlc.name,
                                    Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                if (dlc.installBytes > 0L) {
                                    Text(
                                        formatBytes(context, dlc.installBytes),
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.padding(horizontal = 8.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { SteamSession.backToFolder() }, enabled = !busy) { Text("Back") }
            Button(
                onClick = {
                    when {
                        lockedAntiCheat.isNotEmpty() -> warnLockedAntiCheat = true
                        withoutAntiCheat.isNotEmpty() -> askAntiCheat = true
                        else -> SteamSession.beginInstall()
                    }
                },
                enabled = !busy && selectedNew
            ) { Text("Next") }
        }
        if (warnLockedAntiCheat) {
            val names = lockedAntiCheat.joinToString(", ") { it.name }
            val detail = if (lockedAntiCheat.size == 1) {
                "$names uses Easy Anti-Cheat and does not publish a way to turn it off. The game may start, and a server can remove you from a match."
            } else {
                "$names use Easy Anti-Cheat and do not publish a way to turn it off. The games may start, and a server can remove you from a match."
            }
            AlertDialog(
                onDismissRequest = { warnLockedAntiCheat = false },
                title = { Text("Easy Anti-Cheat") },
                text = { Text(detail) },
                confirmButton = {
                    TextButton(onClick = {
                        warnLockedAntiCheat = false
                        if (withoutAntiCheat.isNotEmpty()) askAntiCheat = true
                        else SteamSession.beginInstall()
                    }) { Text("Install anyway") }
                },
                dismissButton = {
                    TextButton(onClick = { warnLockedAntiCheat = false }) { Text("Go back") }
                },
            )
        }
        if (askAntiCheat) {
            val names = withoutAntiCheat.joinToString(", ") { it.name }
            val detail = if (withoutAntiCheat.size == 1) {
                "$names publishes a start without Easy Anti-Cheat. The game can start. Protected matches will not be available."
            } else {
                "$names publish a start without Easy Anti-Cheat. Those games can start. Protected matches will not be available."
            }
            AlertDialog(
                onDismissRequest = { askAntiCheat = false },
                title = { Text("Easy Anti-Cheat") },
                text = { Text(detail) },
                confirmButton = {
                    TextButton(onClick = {
                        askAntiCheat = false
                        SteamSession.beginInstall(usePublishedWithoutAntiCheat = false)
                    }) { Text("Keep Easy Anti-Cheat") }
                },
                dismissButton = {
                    TextButton(onClick = {
                        askAntiCheat = false
                        SteamSession.beginInstall(usePublishedWithoutAntiCheat = true)
                    }) { Text("Start without it") }
                },
            )
        }
    }
}

@Composable
private fun InstallStep(
    phase: SteamPhase,
    progress: InstallProgress?,
    games: List<com.winlator.cmod.steam.session.SteamGame>,
    installingAppId: Int?,
) {
    val context = LocalContext.current
    val current = games.firstOrNull { it.appId == installingAppId }
    Column(Modifier.fillMaxWidth().widthIn(max = 420.dp)) {
        Text("Configuring the container, Steam, and installing your games.")
        if (phase == SteamPhase.DOWNLOADING && current != null) {
            Spacer(Modifier.height(12.dp))
            GameHeader(current)
            Spacer(Modifier.height(8.dp))
            Text(current.name, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(12.dp))
        if (phase == SteamPhase.DOWNLOADING) {
            val fraction = progress?.fraction
            if (fraction == null) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
            }
            progressDetail(context, progress)?.let { detail ->
                Spacer(Modifier.height(8.dp))
                Text(detail, style = MaterialTheme.typography.bodyMedium)
            }
            Spacer(Modifier.height(12.dp))
            OutlinedButton(onClick = { SteamSession.cancelInstall() }) { Text("Cancel") }
        } else {
            Spacer(Modifier.height(12.dp))
            OutlinedButton(onClick = { SteamSession.chooseMoreGames() }) { Text("Choose more games") }
        }
    }
}

private fun progressDetail(context: android.content.Context, progress: InstallProgress?): String? {
    if (progress == null) return null
    val parts = ArrayList<String>()
    if (progress.totalBytes > 0L) {
        parts.add("${formatBytes(context, progress.doneBytes)} / ${formatBytes(context, progress.totalBytes)}")
    }
    progress.fraction?.let { parts.add("${(it * 100f).toInt().coerceIn(0, 100)}%") }
    if (progress.bytesPerSecond >= 0L) parts.add(formatRate(progress.bytesPerSecond))
    if (progress.remainingMillis >= 0L) parts.add(formatRemaining(progress.remainingMillis))
    return parts.joinToString(" · ").ifBlank { null }
}

private fun formatRate(bytesPerSecond: Long): String {
    val units = arrayOf("B/s", "KB/s", "MB/s", "GB/s")
    var value = bytesPerSecond.toDouble().coerceAtLeast(0.0)
    var unit = 0
    while (value >= 1024.0 && unit < units.lastIndex) {
        value /= 1024.0
        unit++
    }
    val number = if (unit == 0 || value >= 100.0) "%.0f" else "%.1f"
    return number.format(java.util.Locale.US, value) + " " + units[unit]
}

private fun formatRemaining(millis: Long): String {
    val seconds = (millis / 1000L).coerceAtLeast(0L)
    val hours = seconds / 3600L
    val minutes = (seconds % 3600L) / 60L
    val secs = seconds % 60L
    return when {
        hours > 0L -> "$hours h $minutes min left"
        minutes > 0L -> "$minutes min left"
        else -> "$secs s left"
    }
}

// The install banner and the list tile share the first store image that exists.
@Composable
private fun GameHeader(game: com.winlator.cmod.steam.session.SteamGame) {
    val context = LocalContext.current
    val urls = remember(game.appId, game.iconHash) { artUrls(game.appId, game.iconHash) }
    val cache = remember(game.appId) { artCacheFile(context, game.appId, "art") }
    val density = LocalDensity.current
    val width = with(density) { LocalConfiguration.current.screenWidthDp.dp.roundToPx() }
    val height = with(density) { 140.dp.roundToPx() }
    GameArt(cache, urls, width, height, modifier = Modifier.fillMaxWidth().height(140.dp).clip(RoundedCornerShape(6.dp)))
}

@Composable
private fun GameCapsule(game: com.winlator.cmod.steam.session.SteamGame, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val urls = remember(game.appId, game.iconHash) { artUrls(game.appId, game.iconHash) }
    val cache = remember(game.appId) { artCacheFile(context, game.appId, "art") }
    val density = LocalDensity.current
    val width = with(density) { 92.dp.roundToPx() }
    val height = with(density) { 35.dp.roundToPx() }
    GameArt(cache, urls, width, height, modifier = modifier.size(width = 92.dp, height = 35.dp).clip(RoundedCornerShape(3.dp)))
}

@Composable
private fun GameArt(
    cache: File,
    urls: List<String>,
    widthPx: Int,
    heightPx: Int,
    modifier: Modifier,
) {
    Box(modifier) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                ImageView(context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    setBackgroundColor(AndroidColor.rgb(42, 42, 42))
                }
            },
            update = { image ->
                if (image.tag == cache.path) return@AndroidView
                image.tag = cache.path
                loadArt(image, cache, urls, widthPx, heightPx)
            },
            onRelease = { image ->
                image.tag = null
                // The activity is already destroyed when the app is left in the background.
                // Glide.with(activity) throws and kills the process, which cancels the download.
                runCatching { Glide.with(image.context.applicationContext).clear(image) }
            }
        )
    }
}

// Wide store art first. The portrait, the logo and the client icon are later,
// so a game that never uploaded a capsule still gets a picture of itself.
private val ART_FILES = listOf(
    "capsule_231x87.jpg",
    "header.jpg",
    "capsule_467x181.jpg",
    "capsule_616x353.jpg",
    "library_header.jpg",
    "library_hero.jpg",
    "library_600x900.jpg",
    "logo.png",
)

private fun artUrls(appId: Int, iconHash: String): List<String> {
    val base = "https://cdn.cloudflare.steamstatic.com/steam/apps/$appId/"
    val urls = ART_FILES.map { base + it }
    val hash = iconHash.trim().substringAfterLast('/')
    if (hash.isEmpty() || hash.any { it.isWhitespace() }) return urls
    val file = if ('.' in hash) hash else "$hash.jpg"
    return urls + "https://cdn.cloudflare.steamstatic.com/steamcommunity/public/images/apps/$appId/$file"
}

private fun artCacheFile(context: android.content.Context, appId: Int, slot: String): File =
    File(context.applicationContext.cacheDir, "steam-art/$appId-$slot")

// A saved file is shown on the next visit. ".none" means every candidate was missing,
// so opening the library again does not ask the network.
private val artProbe = Executors.newFixedThreadPool(4) { runnable ->
    Thread(runnable, "steam-art").apply { isDaemon = true }
}

private const val ART_MIN_BYTES = 2048

private fun artNoneFile(cache: File) = File(cache.parentFile, cache.name + ".none")

private fun loadArt(image: ImageView, cache: File, urls: List<String>, widthPx: Int, heightPx: Int) {
    if (!image.isAttachedToWindow) {
        image.addOnAttachStateChangeListener(object : android.view.View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: android.view.View) {
                view.removeOnAttachStateChangeListener(this)
                if (image.tag == cache.path) loadArt(image, cache, urls, widthPx, heightPx)
            }

            override fun onViewDetachedFromWindow(view: android.view.View) {
                view.removeOnAttachStateChangeListener(this)
            }
        })
        return
    }
    if (cache.isFile && cache.length() >= ART_MIN_BYTES) {
        showArt(image, cache, cache.path, widthPx, heightPx, onFailed = {
            cache.delete()
            fetchArt(image, cache, urls, widthPx, heightPx)
        })
        return
    }
    if (artNoneFile(cache).isFile) return
    fetchArt(image, cache, urls, widthPx, heightPx)
}

private fun fetchArt(image: ImageView, cache: File, urls: List<String>, widthPx: Int, heightPx: Int) {
    artProbe.execute {
        var saved = false
        for (url in urls) {
            if (image.tag != cache.path) return@execute
            if (downloadArt(url, cache)) {
                saved = true
                break
            }
        }
        image.post {
            if (image.tag != cache.path) return@post
            if (saved) {
                showArt(image, cache, cache.path, widthPx, heightPx, onFailed = { cache.delete() })
            } else {
                cache.parentFile?.mkdirs()
                artNoneFile(cache).createNewFile()
            }
        }
    }
}

// A 200 with a tiny body is a placeholder, not this game's art.
private fun downloadArt(url: String, dest: File): Boolean {
    val connection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 8000
        readTimeout = 8000
        instanceFollowRedirects = true
    }
    return try {
        if (connection.responseCode !in 200..299) return false
        val type = connection.contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        if (type.startsWith("text/")) return false
        val bytes = connection.inputStream.use { it.readBytes() }
        if (bytes.size < ART_MIN_BYTES || !isImage(bytes)) return false
        dest.parentFile?.mkdirs()
        val tmp = File(dest.parentFile, dest.name + ".part")
        tmp.writeBytes(bytes)
        if (dest.exists() && !dest.delete()) tmp.delete()
        if (!tmp.renameTo(dest)) {
            tmp.delete()
            false
        } else {
            artNoneFile(dest).delete()
            true
        }
    } catch (_: Exception) {
        false
    } finally {
        connection.disconnect()
    }
}

private fun isImage(bytes: ByteArray): Boolean {
    if (bytes.size < 12) return false
    if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()) return true
    if (bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte()) return true
    val head = String(bytes, 0, 4, Charsets.US_ASCII)
    return head == "RIFF" || head == "GIF8"
}

private fun showArt(
    image: ImageView,
    model: Any,
    token: String,
    widthPx: Int,
    heightPx: Int,
    onFailed: () -> Unit,
) {
    if (image.tag != token) return
    val context = image.context
    if (context is android.app.Activity && (context.isDestroyed || context.isFinishing)) return
    val requests = try {
        Glide.with(image)
    } catch (_: IllegalArgumentException) {
        return
    }
    val blank = ColorDrawable(AndroidColor.rgb(42, 42, 42))
    requests
        .load(model)
        .override(widthPx, heightPx)
        .centerCrop()
        .placeholder(blank)
        .listener(object : RequestListener<Drawable> {
            override fun onLoadFailed(
                error: GlideException?,
                model: Any?,
                target: Target<Drawable>,
                isFirstResource: Boolean
            ): Boolean {
                image.post {
                    if (image.tag == token) onFailed()
                }
                return true
            }

            override fun onResourceReady(
                resource: Drawable,
                model: Any,
                target: Target<Drawable>?,
                dataSource: DataSource,
                isFirstResource: Boolean
            ): Boolean = false
        })
        .into(image)
}

private fun storageSummary(
    context: android.content.Context,
    free: Long?,
    selectedBytes: Long,
    hasSelection: Boolean,
    unknownSizes: Int,
): String {
    val freeText = if (free != null) "${formatBytes(context, free)} free" else "Free space unavailable"
    if (!hasSelection) return freeText
    val selectedText = when {
        selectedBytes > 0L -> formatBytes(context, selectedBytes) + " to download" +
            if (unknownSizes > 0) ", $unknownSizes without a size" else ""
        unknownSizes > 0 -> if (unknownSizes == 1) "Size unknown" else "$unknownSizes without a size"
        else -> "Nothing left to download"
    }
    return "$selectedText · $freeText"
}

private fun formatBytes(context: android.content.Context, bytes: Long): String =
    Formatter.formatShortFileSize(context, bytes)

// A folder the user just typed may not exist yet. The free space is the volume
// of the nearest directory that does.
private fun freeBytes(path: String?): Long? {
    val trimmed = path?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    var file = File(trimmed)
    var guard = 0
    while (!file.exists() && guard++ < 8) {
        file = file.parentFile ?: return null
    }
    if (!file.exists()) return null
    return try {
        StatFs(file.absolutePath).availableBytes
    } catch (error: Exception) {
        val space = file.usableSpace
        if (space > 0L) space else null
    }
}
