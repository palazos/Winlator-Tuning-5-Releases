package com.winlator.cmod.steam.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.winlator.cmod.games.TreeUriResolver
import com.winlator.cmod.steam.session.SteamSession
import java.io.File

// The system folder picker has to be an Activity: the library is already started,
// so it cannot register a new result contract.
class SteamDirectoryActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        val picker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val uri = result.data?.data
            if (result.resultCode == Activity.RESULT_OK && uri != null) {
                val flags = result.data?.flags ?: 0
                val take = flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                if (take != 0) {
                    runCatching { contentResolver.takePersistableUriPermission(uri, take) }
                }
                val path = pathOf(uri)
                if (path != null) {
                    File(path).mkdirs()
                    SteamSession.useFolder(path)
                } else {
                    Toast.makeText(
                        this,
                        "This folder isn't reachable as a regular path. Pick one on internal storage or an SD card.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
            finish()
        }
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            )
        }
        picker.launch(intent)
    }

    // primary: is internal storage. A removable card uses its volume id,
    // such as "ABCD-1234:Games", which is /storage/ABCD-1234/Games.
    private fun pathOf(uri: Uri): String? {
        TreeUriResolver.resolveToFile(this, uri)?.let { return it.absolutePath }
        val document = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull() ?: return null
        val split = document.split(":", limit = 2)
        val volume = split[0]
        val relative = split.getOrElse(1) { "" }
        val mount = if (volume.equals("primary", ignoreCase = true)) {
            Environment.getExternalStorageDirectory()
        } else {
            File("/storage", volume)
        }
        if (!mount.isDirectory) return null
        return if (relative.isEmpty()) mount.absolutePath else File(mount, relative).absolutePath
    }
}
