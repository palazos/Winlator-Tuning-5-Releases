package com.winlator.cmod.steam.core

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log

// Chunk downloads leave gaps. Without a lock the radio sleeps in those gaps and the rate drops.
object SteamWifi {
    private const val TAG = "WinlatorSteam"
    private var lock: WifiManager.WifiLock? = null
    private var holds = 0

    fun hold(context: Context) {
        synchronized(this) {
            holds++
            if (lock?.isHeld == true) return
            try {
                val manager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                    ?: return
                @Suppress("DEPRECATION")
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                lock = manager.createWifiLock(mode, "steam").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            } catch (error: RuntimeException) {
                Log.w(TAG, "Wi-Fi lock unavailable", error)
            }
        }
    }

    fun release() {
        synchronized(this) {
            if (holds > 0) holds--
            if (holds > 0) return
            try {
                lock?.takeIf { it.isHeld }?.release()
            } catch (error: RuntimeException) {
                Log.w(TAG, "Wi-Fi lock release failed", error)
            }
            lock = null
        }
    }
}
