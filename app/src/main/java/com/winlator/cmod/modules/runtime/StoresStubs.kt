package com.winlator.cmod.modules.runtime

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.IBinder
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import com.winlator.cmod.R
import com.winlator.cmod.steam.ImmersiveSteamActivity
import com.winlator.cmod.stores.api.StoresActivityHost
import com.winlator.cmod.stores.api.StoresFragmentHost
import com.winlator.cmod.stores.api.StoresServiceHost
import com.winlator.cmod.ui.uiStr

/** Manifest entry points that run the real screen from the Stores module when it is installed. */
open class StoresStubActivity(private val kind: String) : ImmersiveSteamActivity() {
    private var host: StoresActivityHost? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        host = StoresBridge.attachActivity(this, kind, savedInstanceState)
        if (host == null) {
            Toast.makeText(this, uiStr(R.string.stores_module_required), Toast.LENGTH_LONG).show()
            finish()
        }
    }

    override fun onResume() {
        super.onResume()
        host?.onResume(this)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        host?.onSaveInstanceState(this, outState)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (host?.onBackPressed(this) != true) @Suppress("DEPRECATION") super.onBackPressed()
    }

    override fun onDestroy() {
        host?.onDestroy(this)
        host = null
        super.onDestroy()
    }
}

open class StoresStubFragment(private val kind: String) : Fragment() {
    private var host: StoresFragmentHost? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View? {
        host = StoresBridge.fragmentHost(this, kind)
        return host?.onCreateView(this, inflater, container, savedInstanceState) ?: View(requireContext())
    }

    override fun onResume() {
        super.onResume()
        host?.onResume(this)
    }
}

open class StoresStubService(private val kind: String, private val notificationId: Int) : Service() {
    private var host: StoresServiceHost? = null

    private fun resolve(): StoresServiceHost? =
        host ?: StoresBridge.serviceHost(kind, this).also { host = it }

    override fun onCreate() {
        super.onCreate()
        resolve()?.onCreate(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val h = resolve()
        if (h == null) {
            // startForegroundService() requires startForeground() even when we stop right away.
            leaveForeground()
            stopSelf()
            return START_NOT_STICKY
        }
        return h.onStartCommand(this, intent, flags, startId)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        host?.onTaskRemoved(this, rootIntent)
        super.onTaskRemoved(rootIntent)
    }

    override fun onBind(intent: Intent?): IBinder? = host?.onBind(intent)

    override fun onDestroy() {
        host?.onDestroy(this)
        host = null
        super.onDestroy()
    }

    private fun leaveForeground() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("stores_stub", "Stores", NotificationManager.IMPORTANCE_MIN))
        val notification = Notification.Builder(this, "stores_stub").setSmallIcon(android.R.drawable.stat_sys_download).build()
        runCatching { startForeground(notificationId, notification) }
        stopForeground(STOP_FOREGROUND_REMOVE)
    }
}
