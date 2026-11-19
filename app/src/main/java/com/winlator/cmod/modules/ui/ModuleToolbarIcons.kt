package com.winlator.cmod.modules.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import com.winlator.cmod.modules.ModuleRegistry
import com.winlator.cmod.modules.runtime.VpnBridge
import com.winlator.cmod.ui.library.LibraryTopIcon

@Composable
fun ModuleLibraryToolbarIcons() {
    val context = LocalContext.current
    val installed by ModuleRegistry.installedIds.collectAsState()
    val contributions = remember(installed) {
        ModuleRegistry.contributionsFor(ModuleUiActions.SLOT_LIBRARY_TOOLBAR)
    }
    for (contribution in contributions) {
        val icon = iconFor(contribution.id) ?: continue
        LibraryTopIcon(icon, false) {
            ModuleUiActions.invoke(context, contribution.id)
        }
    }
}

private fun iconFor(contributionId: String): ImageVector? = when (contributionId) {
    VpnBridge.CONTRIBUTION_ID -> Icons.Outlined.Groups
    else -> Icons.Outlined.Groups
}
