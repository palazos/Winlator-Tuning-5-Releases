package com.winlator.cmod.steam

import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import com.winlator.cmod.ui.applyAppFullscreen

/** Legacy Android 9+ immersive flags and insets behavior, shared by both Steam screens. */
open class ImmersiveSteamActivity : AppCompatActivity() {
    private val restoreBars = Runnable { applySteamFullscreen() }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        applySteamFullscreen()
    }
    @Suppress("DEPRECATION")
    private fun applySteamFullscreen() {
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        window.clearFlags(WindowManager.LayoutParams.FLAG_FORCE_NOT_FULLSCREEN or WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS or WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION)
        applyAppFullscreen(this)
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
    }
    override fun onResume() { super.onResume(); applySteamFullscreen(); window.decorView.post(restoreBars) }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) { applySteamFullscreen(); window.decorView.removeCallbacks(restoreBars); window.decorView.post(restoreBars) }
    }
    override fun onDestroy() { window.decorView.removeCallbacks(restoreBars); super.onDestroy() }
}
