package com.winlator.cmod.steam.ui

import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import java.io.File
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.unit.dp
import com.bumptech.glide.Glide
import com.winlator.cmod.R
import com.winlator.cmod.steam.library.SteamLibrary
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
    val copiedBytes = SteamSession.copiedBytes
    // revision is the signal that the session published a new snapshot
    revision.let { }

    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Steam", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Medium)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onClose) { Text("Close") }
            }
            if (status.isNotBlank()) {
                Text(status, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
            }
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
                    libraryDir, games, account, phase, wizard, selectedIds, installedIds, copiedBytes
                )
                SteamPhase.FAILED -> {
                    Text("Open Steam again to retry.")
                    OutlinedButton(onClick = { SteamSession.signOut() }) { Text("Retry") }
                }
            }
        }
    }
}

@Composable
private fun Credentials(qr: android.graphics.Bitmap?) {
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    Column(Modifier.verticalScroll(rememberScrollState()).widthIn(max = 420.dp)) {
        if (qr != null) {
            Image(qr.asImageBitmap(), "Steam QR code", Modifier.size(220.dp))
            Spacer(Modifier.height(8.dp))
            Text("Scan it with the Steam app. You can also sign in with a password.")
            Spacer(Modifier.height(12.dp))
        }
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
    copiedBytes: Map<Int, Long>
) {
    when (wizard) {
        SteamWizard.FOLDER -> FolderStep(libraryDir, account)
        SteamWizard.GAMES -> GamesStep(libraryDir, games, selectedIds, installedIds, copiedBytes, phase)
        SteamWizard.INSTALL -> InstallStep(phase)
    }
}

@Composable
private fun FolderStep(libraryDir: String?, account: String?) {
    val context = LocalContext.current
    val privatePath = SteamLibrary.privateLibrary(context).absolutePath
    val usingPrivate = libraryDir?.trimEnd('/') == privatePath.trimEnd('/')
    var privateFolder by remember(libraryDir) { mutableStateOf(usingPrivate) }
    var typedPath by remember(libraryDir) { mutableStateOf(if (usingPrivate) "" else libraryDir ?: "") }
    val chosenPath = if (privateFolder) privatePath else typedPath
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(account ?: "Games folder", fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            TextButton(onClick = { SteamSession.signOut() }) { Text("Sign out") }
        }
        Spacer(Modifier.height(8.dp))
        Text("Choose where the games and the Steam client are stored.")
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
        val free = freeBytes(chosenPath)
        if (free != null) {
            Spacer(Modifier.height(8.dp))
            Text("${formatBytes(context, free)} free", style = MaterialTheme.typography.bodyMedium)
        }
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = {
                if (privateFolder) SteamLibrary.privateLibrary(context).mkdirs()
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
    copiedBytes: Map<Int, Long>,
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
    val selectedBytes = picking.sumOf { bytesToFetch(it, copiedBytes) ?: 0L }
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
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val alreadyInstalled = game.appId in installed
                    Checkbox(
                        checked = game.appId in selected && !alreadyInstalled,
                        enabled = !busy && !alreadyInstalled,
                        onCheckedChange = { if (!alreadyInstalled) SteamSession.toggleGame(game.appId) }
                    )
                    GameCapsule(game.appId, Modifier.padding(end = 8.dp))
                    Text(
                        game.name,
                        Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val copied = copiedBytes[game.appId] ?: 0L
                    val remain = game.installBytes?.let { (it - copied).coerceAtLeast(0L) }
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
                        TextButton(
                            onClick = { pendingUninstall = game },
                            enabled = !busy
                        ) { Text("Uninstall") }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { SteamSession.backToFolder() }, enabled = !busy) { Text("Back") }
            Button(
                onClick = { SteamSession.beginInstall() },
                enabled = !busy && selectedNew
            ) { Text("Next") }
        }
    }
}

@Composable
private fun InstallStep(phase: SteamPhase) {
    Column(Modifier.widthIn(max = 420.dp)) {
        Text("Configuring the container, Steam, and installing your games.")
        Spacer(Modifier.height(12.dp))
        if (phase == SteamPhase.DOWNLOADING) {
            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
        } else {
            Spacer(Modifier.height(12.dp))
            OutlinedButton(onClick = { SteamSession.chooseMoreGames() }) { Text("Choose more games") }
        }
    }
}

// The store capsule is 231x87. A missing image stays a blank tile so the names line up.
@Composable
private fun GameCapsule(appId: Int, modifier: Modifier = Modifier) {
    val url = "https://cdn.cloudflare.steamstatic.com/steam/apps/$appId/capsule_231x87.jpg"
    AndroidView(
        modifier = modifier.size(width = 92.dp, height = 35.dp).clip(RoundedCornerShape(3.dp)),
        factory = { context ->
            ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        },
        update = { image ->
            val blank = ColorDrawable(AndroidColor.rgb(42, 42, 42))
            Glide.with(image)
                .load(url)
                .centerCrop()
                .placeholder(blank)
                .error(ColorDrawable(AndroidColor.rgb(42, 42, 42)))
                .into(image)
        },
        onRelease = { image -> Glide.with(image).clear(image) }
    )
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

private fun bytesToFetch(game: com.winlator.cmod.steam.session.SteamGame, copiedBytes: Map<Int, Long>): Long? {
    val total = game.installBytes ?: return null
    val copied = copiedBytes[game.appId] ?: 0L
    return (total - copied).coerceAtLeast(0L)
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
