package com.winlator.cmod.steam.ui

import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.unit.dp
import com.winlator.cmod.R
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
                    libraryDir, games, account, phase, wizard, selectedIds, installedIds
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
    installedIds: Set<Int>
) {
    when (wizard) {
        SteamWizard.FOLDER -> FolderStep(libraryDir, account)
        SteamWizard.GAMES -> GamesStep(games, selectedIds, installedIds, phase)
        SteamWizard.INSTALL -> InstallStep(phase)
    }
}

@Composable
private fun FolderStep(libraryDir: String?, account: String?) {
    val context = LocalContext.current
    var typedPath by remember(libraryDir) { mutableStateOf(libraryDir ?: "") }
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(account ?: "Games folder", fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            TextButton(onClick = { SteamSession.signOut() }) { Text("Sign out") }
        }
        Spacer(Modifier.height(8.dp))
        Text("Choose the folder where the games and the Steam client will be stored.")
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            typedPath,
            { typedPath = it },
            Modifier.fillMaxWidth(),
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            keyboardActions = KeyboardActions(onNext = { SteamSession.useFolder(typedPath) })
        )
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                context.startActivity(android.content.Intent(context, SteamDirectoryActivity::class.java))
            }) { Text("Choose") }
            Button(
                onClick = { SteamSession.useFolder(typedPath) },
                enabled = typedPath.isNotBlank()
            ) { Text("Next") }
        }
    }
}

@Composable
private fun GamesStep(
    games: List<com.winlator.cmod.steam.session.SteamGame>,
    selected: Set<Int>,
    installed: Set<Int>,
    phase: SteamPhase
) {
    var query by remember { mutableStateOf("") }
    var pendingUninstall by remember { mutableStateOf<com.winlator.cmod.steam.session.SteamGame?>(null) }
    DisposableEffect(Unit) {
        SteamSession.refreshInstalled()
        onDispose { }
    }
    val busy = phase == SteamPhase.DOWNLOADING
    val selectedNew = selected.any { it !in installed }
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
                    Text(game.name, Modifier.weight(1f))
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
