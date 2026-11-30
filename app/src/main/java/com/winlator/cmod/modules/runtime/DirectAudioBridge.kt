package com.winlator.cmod.modules.runtime

import android.content.Context
import android.util.Log
import androidx.compose.runtime.Composable
import com.winlator.cmod.container.Container
import com.winlator.cmod.container.Shortcut
import com.winlator.cmod.core.EnvVars
import com.winlator.cmod.core.ProcessHelper
import com.winlator.cmod.core.StringUtils
import com.winlator.cmod.directaudio.api.DirectAudioContract
import com.winlator.cmod.directaudio.api.DirectAudioPlugin
import com.winlator.cmod.modules.ModuleIds
import com.winlator.cmod.modules.ModuleStore
import java.io.File

/** Product-side access to Direct Audio. Absent plugin keeps Alsa-Oboe and PulseAudio-GN. */
object DirectAudioBridge {
    private const val TAG = "TuningModules"

    @Volatile private var plugin: DirectAudioPlugin? = null
    @Volatile private var appContext: Context? = null
    @Volatile private var relayPid: Int = -1

    @JvmStatic
    fun attach(context: Context) {
        appContext = context.applicationContext
        plugin()?.attach(context)
    }

    /** Spinner entry, or null when this Proton cannot run the driver. */
    @JvmStatic
    fun driverEntry(context: Context, wineVersion: String?): String? {
        val loaded = plugin(context) ?: return null
        return if (loaded.supports(wineVersion)) DirectAudioContract.DRIVER_ID else null
    }

    @JvmStatic
    fun supports(context: Context, wineVersion: String?): Boolean = driverEntry(context, wineVersion) != null

    /**
     * Driver id to launch. A saved directaudio value is rewritten to Alsa-Oboe when the
     * module is gone or this Proton is not 11 arm64ec, on the shortcut or the container
     * that actually stored it.
     */
    @JvmStatic
    fun effectiveDriver(context: Context, wineVersion: String?, container: Container, shortcut: Shortcut?): String {
        val shortcutRaw = shortcut?.getExtra("audioDriver", "")?.trim().orEmpty()
        val explicit = shortcutRaw.isNotEmpty()
        val wantsDirect = if (explicit) isDirect(shortcutRaw) else isDirect(container.audioDriver)
        if (!wantsDirect) {
            return if (explicit) Container.normalizeAudioDriver(shortcutRaw) else container.audioDriver
        }
        if (supports(context, wineVersion)) return DirectAudioContract.DRIVER_ID
        val fallback = Container.DEFAULT_AUDIO_DRIVER
        if (explicit && shortcut != null) {
            shortcut.putExtra("audioDriver", fallback)
            shortcut.putExtra(DirectAudioContract.MIC_EXTRA, null)
            shortcut.saveData()
        } else {
            container.audioDriver = fallback
            container.putExtra(DirectAudioContract.MIC_EXTRA, null)
            container.saveData()
        }
        return fallback
    }

    @JvmStatic
    fun micWanted(container: Container, shortcut: Shortcut?): Boolean {
        val own = shortcut?.getExtra(DirectAudioContract.MIC_EXTRA, "")?.trim().orEmpty()
        val value = if (own.isNotEmpty()) own else container.getExtra(DirectAudioContract.MIC_EXTRA, "0")
        return value == "1"
    }

    /** Copies the bionic driver into the Proton tree and points Wine at it. No relay on this Proton. */
    @JvmStatic
    fun activate(context: Context, mic: Boolean, env: EnvVars, wineLib: File?, winePrefix: File?): Boolean {
        stop()
        val launch = plugin(context)?.prepare(context, wineLib?.absolutePath ?: "", winePrefix?.absolutePath ?: "") ?: return false
        if (launch.relayCommand.isNotEmpty()) {
            val pid = ProcessHelper.exec(launch.relayCommand, launch.relayEnv.toTypedArray(), context.filesDir)
            if (pid <= 0) {
                Log.w(TAG, "Direct Audio relay did not start")
                return false
            }
            relayPid = pid
            env.put(DirectAudioContract.RELAY_ENV, launch.relaySocket)
        }
        val existing = env.get(DirectAudioContract.WINE_DLL_ENV)
        env.put(
            DirectAudioContract.WINE_DLL_ENV,
            if (existing.isEmpty()) launch.wineDllPath else launch.wineDllPath + ":" + existing
        )
        if (mic) env.put(DirectAudioContract.MIC_ENV, "1")
        return true
    }

    /** True when the installed module can set the driver's buffer. */
    @JvmStatic
    fun hasBufferPresets(): Boolean = plugin?.bufferLaunchKeys("")?.isNotEmpty() == true

    /** Turns a saved preset into the env the driver reads, and clears the live mailbox. */
    @JvmStatic
    fun applyBuffer(context: Context, env: EnvVars) {
        val keys = plugin?.bufferLaunchKeys(env.toString()).orEmpty()
        if (keys.isEmpty()) return
        listOf("PERF", "ADAPTIVE", "BF", "MS", "MBF").forEach { env.remove("BANNER_AUDIO_DIRECT_$it") }
        keys.forEach { (name, value) -> env.put(name, value) }
        val mailbox = File(context.filesDir, "banner_audio_directaudio.rt")
        if (mailbox.exists()) mailbox.delete()
        env.put("BANNER_AUDIO_DIRECT_RUNTIME", mailbox.absolutePath)
    }

    /** Writes the mailbox the running driver polls. */
    @JvmStatic
    fun writeRuntime(context: Context, env: String) {
        val text = plugin?.runtimeMailbox(env).orEmpty()
        if (text.isEmpty()) return
        File(context.filesDir, "banner_audio_directaudio.rt").writeText(text)
    }

    @Composable
    @JvmStatic
    fun AudioPanel(readEnv: String, writeEnv: String, persist: Boolean, onApply: (String) -> Unit) {
        plugin?.AudioPanel(readEnv, writeEnv, persist, onApply)
    }

    @JvmStatic
    fun stop() {
        val pid = relayPid
        if (pid > 0) ProcessHelper.terminateProcess(pid)
        relayPid = -1
    }

    @JvmStatic
    fun noteUnloaded() {
        stop()
        plugin?.noteUnloaded()
        plugin = null
        val ctx = appContext
        if (ctx != null) ModuleDexLoader.drop(ctx, ModuleIds.DIRECTAUDIO)
    }

    private fun isDirect(value: String?): Boolean =
        DirectAudioContract.DRIVER_ID == StringUtils.parseIdentifier(value ?: "")

    private fun plugin(context: Context? = null): DirectAudioPlugin? {
        plugin?.let { return it }
        val ctx = (context ?: appContext)?.applicationContext ?: return null
        if (!ModuleStore.isInstalled(ctx, ModuleIds.DIRECTAUDIO)) return null
        val clazz = ModuleDexLoader.loadClass(ctx, ModuleIds.DIRECTAUDIO, DirectAudioContract.PLUGIN_CLASS)
            ?: return null
        return try {
            val instance = clazz.getDeclaredConstructor().newInstance() as DirectAudioPlugin
            instance.attach(ctx)
            plugin = instance
            instance
        } catch (e: Exception) {
            Log.w(TAG, "Direct Audio plugin init failed: ${e.message}")
            null
        }
    }
}
