package com.winlator.cmod.steam.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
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

    private fun pathOf(uri: Uri): String? {
        val document = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull() ?: return null
        if (!document.startsWith("primary:")) return null
        val relative = document.removePrefix("primary:")
        val root = Environment.getExternalStorageDirectory().absolutePath
        return if (relative.isEmpty()) root else "$root/$relative"
    }
}
