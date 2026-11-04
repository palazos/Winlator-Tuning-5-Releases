package com.winlator.cmod.steam.ui

import android.content.Context
import android.content.ContextWrapper
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.winlator.cmod.R
import com.winlator.cmod.steam.core.SteamFeature

object SteamEntry {
    const val MENU_ID = 0x5354

    @JvmStatic
    var onLibraryChanged: Runnable? = null

    // The library stays on screen under the dialog, so it has to be asked to reread shortcuts.
    @JvmStatic
    fun refreshLibrary() {
        val refresh = onLibraryChanged ?: return
        if (Looper.myLooper() == Looper.getMainLooper()) refresh.run()
        else Handler(Looper.getMainLooper()).post { onLibraryChanged?.run() }
    }

    @JvmStatic
    fun show(context: Context) {
        if (!SteamFeature.ENABLED) return
        findActivity(context)?.let { SteamDialog.show(it) }
    }

    private fun findActivity(context: Context): ComponentActivity? {
        var current: Context? = context
        while (current is ContextWrapper) {
            if (current is ComponentActivity) return current
            current = current.baseContext
        }
        return null
    }
}

@Composable
fun SteamTopIcon() {
    if (!SteamFeature.ENABLED) return
    val context = LocalContext.current
    val whiteTheme = MaterialTheme.colorScheme.background.luminance() > .65f
    val background = if (whiteTheme) Color.Black.copy(.78f) else Color.Transparent
    val content = if (whiteTheme) Color.White else Color.White.copy(.68f)
    Surface(
        onClick = { SteamEntry.show(context) },
        modifier = Modifier.padding(horizontal = 3.dp),
        shape = RoundedCornerShape(12.dp),
        color = background,
        contentColor = content
    ) {
        Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.steam_ic_steam), "Steam", modifier = Modifier.size(23.dp))
        }
    }
}
