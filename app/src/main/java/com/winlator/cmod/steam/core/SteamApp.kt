package com.winlator.cmod.steam.core

import android.app.Application
import android.content.Context

// Each worker that inflates a Steam chunk keeps an 8 MB LZMA window for the
// life of the thread. The default pool grows until those windows fill the
// 512 MB Java heap and the process dies, which is what happens once a
// download has been running in the background.
class SteamApp : Application() {
    override fun attachBaseContext(base: Context) {
        System.setProperty("kotlinx.coroutines.scheduler.core.pool.size", "8")
        System.setProperty("kotlinx.coroutines.scheduler.max.pool.size", "24")
        // File setup for a depot of tiny files runs on the IO pool, and so do
        // the chunk downloads. 24 left those downloads waiting behind setLength.
        // The 8 MB inflate windows stay on the default pool, capped above.
        System.setProperty("kotlinx.coroutines.io.parallelism", "64")
        super.attachBaseContext(base)
    }
}
