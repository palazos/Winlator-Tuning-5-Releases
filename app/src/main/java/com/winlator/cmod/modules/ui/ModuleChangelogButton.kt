package com.winlator.cmod.modules.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.winlator.cmod.modules.ModuleReleaseNotes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun ModuleChangelogButton(githubRepo: String) {
    if (githubRepo.isBlank()) return
    var open by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var notes by remember { mutableStateOf<ModuleReleaseNotes.Notes?>(null) }
    LaunchedEffect(open) {
        if (!open || notes != null) return@LaunchedEffect
        loading = true
        failed = false
        val loaded = withContext(Dispatchers.IO) { ModuleReleaseNotes.fetch(githubRepo) }
        notes = loaded
        failed = loaded == null
        loading = false
    }
    Box {
        IconButton(onClick = { open = !open }, modifier = Modifier.size(36.dp)) {
            Icon(
                Icons.Outlined.History,
                contentDescription = "Latest update",
                modifier = Modifier.size(20.dp),
            )
        }
        if (open) {
            Popup(
                alignment = Alignment.TopEnd,
                onDismissRequest = { open = false },
                properties = PopupProperties(focusable = true),
            ) {
                Surface(
                    modifier = Modifier
                        .padding(top = 36.dp)
                        .widthIn(max = 300.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    shadowElevation = 6.dp,
                ) {
                    Column(
                        Modifier
                            .heightIn(max = 280.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            "Latest update",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        when {
                            loading -> {
                                Spacer(Modifier.height(4.dp))
                                CircularProgressIndicator(
                                    Modifier.size(18.dp).align(Alignment.CenterHorizontally),
                                    strokeWidth = 2.dp,
                                )
                            }
                            failed -> Text(
                                "Could not load the release notes.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            else -> {
                                val shown = notes
                                if (shown != null && shown.version.isNotBlank()) {
                                    Text(shown.version, style = MaterialTheme.typography.labelMedium)
                                }
                                Text(
                                    shown?.body?.takeIf { it.isNotBlank() } ?: "No notes for this release.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (shown?.body.isNullOrBlank())
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    else MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
