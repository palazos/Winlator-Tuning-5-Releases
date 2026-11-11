package com.winlator.cmod.core

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log

// The radio sleeps between packets unless a session holds it. That gap shows up
// as a stall while a game is sending. Released when the session ends.
object SessionWifi {
    private const val TAG = "WinlatorSession"
    private var lock: WifiManager.WifiLock? = null

    @JvmStatic
    fun hold(context: Context) {
        synchronized(this) {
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
                lock = manager.createWifiLock(mode, "session").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            } catch (error: RuntimeException) {
                Log.w(TAG, "Wi-Fi lock unavailable", error)
            }
        }
    }

    @JvmStatic
    fun release() {
        synchronized(this) {
            try {
                lock?.takeIf { it.isHeld }?.release()
            } catch (error: RuntimeException) {
                Log.w(TAG, "Wi-Fi lock release failed", error)
            }
            lock = null
        }
    }
}
