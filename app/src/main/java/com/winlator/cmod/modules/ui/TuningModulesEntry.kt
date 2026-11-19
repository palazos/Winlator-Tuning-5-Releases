package com.winlator.cmod.modules.ui

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.winlator.cmod.ui.library.LibraryTopIcon

object TuningModulesEntry {
    const val MENU_ID = 0x544D // 'TM'

    @JvmStatic
    fun show(context: Context) {
        findActivity(context)?.let { TuningModulesDialog.show(it) }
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
fun TuningModulesTopIcon() {
    val context = LocalContext.current
    LibraryTopIcon(Icons.Outlined.Extension, false) { TuningModulesEntry.show(context) }
}
