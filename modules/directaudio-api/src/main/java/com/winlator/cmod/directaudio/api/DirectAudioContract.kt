package com.winlator.cmod.directaudio.api

import android.content.Context
import androidx.compose.runtime.Composable

/** Paths and ids the product shell and the dex plugin share. */
object DirectAudioContract {
    const val MODULE_ID = "directaudio"
    const val DRIVER_ID = "directaudio"
    const val DRIVER_LABEL = "Direct Audio"
    const val MIC_EXTRA = "directAudioMic"
    const val PLUGIN_CLASS = "com.winlator.cmod.directaudio.plugin.DirectAudioPluginImpl"
    const val RELAY_LIB = "libdirectaudiorelay.so"
    const val RELAY_ENV = "BANNER_AUDIO_DIRECT_RELAY"
    const val MIC_ENV = "BANNER_AUDIO_DIRECT_MIC"
    const val WINE_DLL_ENV = "WINEDLLPATH"

    /** Proton 11 arm64ec only. A mismatch loads and stays silent. */
    fun supportsWine(wineVersion: String?): Boolean {
        if (wineVersion.isNullOrBlank()) return false
        val id = wineVersion.lowercase()
        return id.startsWith("proton-11.0") && id.endsWith("-arm64ec")
    }
}

/** What the plugin prepared. The shell starts the relay process. */
data class DirectAudioLaunch(
    val wineDllPath: String,
    val relaySocket: String,
    val relayCommand: String,
    val relayEnv: List<String>,
)

/** Dex-loaded Direct Audio plugin. */
interface DirectAudioPlugin {
    fun attach(context: Context)
    fun noteUnloaded()
    fun supports(wineVersion: String?): Boolean
    fun prepare(context: Context, wineLibPath: String, winePrefixPath: String): DirectAudioLaunch?

    /** Driver env for this launch. Empty when this module build has no buffer presets. */
    fun bufferLaunchKeys(env: String): Map<String, String> = emptyMap()

    /** Mailbox body the running driver polls. Empty when this build has no live buffer. */
    fun runtimeMailbox(env: String): String = ""

    /** Preset list. [readEnv] supplies the current choice. [writeEnv] is the string the choice is merged into. */
    @Composable fun AudioPanel(readEnv: String, writeEnv: String, persist: Boolean, onApply: (String) -> Unit) {}
}
