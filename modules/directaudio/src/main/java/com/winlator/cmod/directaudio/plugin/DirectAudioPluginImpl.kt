package com.winlator.cmod.directaudio.plugin

import android.content.Context
import android.util.Log
import androidx.compose.runtime.Composable
import com.winlator.cmod.directaudio.api.DirectAudioContract
import com.winlator.cmod.directaudio.api.DirectAudioLaunch
import com.winlator.cmod.directaudio.api.DirectAudioPlugin
import java.io.File

/** Installs the bionic Wine driver next to this Proton. This Proton's ntdll is bionic, so the glibc relay build cannot load. */
class DirectAudioPluginImpl : DirectAudioPlugin {
    override fun attach(context: Context) {}

    override fun noteUnloaded() {}

    override fun supports(wineVersion: String?): Boolean = DirectAudioContract.supportsWine(wineVersion)

    override fun prepare(context: Context, wineLibPath: String, winePrefixPath: String): DirectAudioLaunch? {
        val page = android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE)
        val sdk = if (page >= 16384) "sdk35" else "sdk28"
        val bundled = File(context.filesDir, "tuning-modules/${DirectAudioContract.MODULE_ID}/wine/$sdk")
        val unix = File(bundled, "aarch64-unix/winedirectaudio.so")
        val pe64 = File(bundled, "aarch64-windows/winedirectaudio.drv")
        val pe32 = File(bundled, "i386-windows/winedirectaudio.drv")
        if (!unix.isFile || !pe64.isFile || !pe32.isFile) {
            Log.w(TAG, "Wine driver files missing under ${bundled.path}")
            return null
        }
        val wineLib = File(wineLibPath)
        if (wineLib.isDirectory) {
            try {
                copyFile(unix, File(wineLib, "aarch64-unix/winedirectaudio.so"))
                copyFile(pe64, File(wineLib, "aarch64-windows/winedirectaudio.drv"))
                if (File(wineLib, "i386-windows").isDirectory) {
                    copyFile(pe32, File(wineLib, "i386-windows/winedirectaudio.drv"))
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Could not copy the driver into ${wineLib.path}", t)
            }
        }
        val prefix = File(winePrefixPath)
        if (prefix.isDirectory) {
            try {
                copyFile(pe64, File(prefix, "drive_c/windows/system32/winedirectaudio.drv"))
                copyFile(pe32, File(prefix, "drive_c/windows/syswow64/winedirectaudio.drv"))
            } catch (t: Throwable) {
                Log.w(TAG, "Could not copy the driver into the prefix", t)
            }
        }
        return DirectAudioLaunch(
            wineDllPath = bundled.absolutePath,
            relaySocket = "",
            relayCommand = "",
            relayEnv = emptyList(),
        )
    }

    override fun bufferLaunchKeys(env: String): Map<String, String> = DirectAudioBuffer.launchKeys(env)

    override fun runtimeMailbox(env: String): String = DirectAudioBuffer.mailbox(env)

    @Composable
    override fun AudioPanel(readEnv: String, writeEnv: String, persist: Boolean, onApply: (String) -> Unit) {
        DirectAudioBuffer.Panel(readEnv, writeEnv, persist, onApply)
    }

    private fun copyFile(src: File, dst: File) {
        dst.parentFile?.mkdirs()
        val tmp = File(dst.parentFile, dst.name + ".new")
        src.inputStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
        tmp.setReadable(true, false)
        if (!tmp.renameTo(dst)) {
            tmp.copyTo(dst, overwrite = true)
            tmp.delete()
        }
        dst.setReadable(true, false)
    }

    private companion object {
        const val TAG = "DirectAudio"
    }
}
