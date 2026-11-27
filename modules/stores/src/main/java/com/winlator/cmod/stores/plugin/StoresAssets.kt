package com.winlator.cmod.stores.plugin

import android.content.Context
import java.io.File

/** Bundled Steam files ship inside the module zip, not the APK. */
object StoresAssets {
    fun moduleDir(context: Context): File =
        File(context.applicationContext.filesDir, "tuning-modules/stores")

    fun ludashiSteam(context: Context): File = File(moduleDir(context), "assets/ludashisteam")
}
