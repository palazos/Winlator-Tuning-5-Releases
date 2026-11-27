package com.winlator.cmod.gog

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.webkit.*
import android.widget.Toast
import com.winlator.cmod.steam.ImmersiveSteamActivity
import com.winlator.cmod.stores.api.StoresActivityHost
import java.util.UUID

class GogLoginActivityUi : StoresActivityHost {
    private lateinit var browser: WebView
    private lateinit var state: String
    private var completed = false
    override fun onCreate(activity: Activity, savedInstanceState: Bundle?) { (activity as ImmersiveSteamActivity).create(savedInstanceState) }
    private fun ImmersiveSteamActivity.create(savedInstanceState: Bundle?) {
        if (!GogSettings.enabled(this)) { finish(); return }
        state = savedInstanceState?.getString("oauth-state") ?: UUID.randomUUID().toString()
        browser = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (!request.isForMainFrame) return false
                    val url = request.url.toString()
                    return try {
                        val code = GogApi.callback(url, state)
                        if (code != null) {
                            if (!completed) {
                                completed = true
                                setResult(Activity.RESULT_OK, Intent().putExtra("code", code)); finish()
                            }
                            true
                        } else !GogApi.trusted(url)
                    } catch (error: Exception) {
                        Toast.makeText(this@create, error.message, Toast.LENGTH_LONG).show()
                        setResult(Activity.RESULT_CANCELED); finish(); true
                    }
                }
            }
        }
        setContentView(browser)
        if (savedInstanceState == null || browser.restoreState(savedInstanceState) == null) browser.loadUrl(GogApi.loginUrl(state))
    }
    override fun onSaveInstanceState(activity: Activity, outState: Bundle) {
        if (!::browser.isInitialized) return
        outState.putString("oauth-state", state); browser.saveState(outState)
    }
    override fun onBackPressed(activity: Activity): Boolean {
        if (::browser.isInitialized && browser.canGoBack()) { browser.goBack(); return true }
        return false
    }
    override fun onDestroy(activity: Activity) { if (::browser.isInitialized) { browser.stopLoading(); browser.destroy() } }
}
