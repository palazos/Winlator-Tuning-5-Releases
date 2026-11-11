package com.winlator.cmod.steam.library

import android.util.Log
import java.io.File

// Byte replacements for Steam games, applied when the files are on disk.
// A later launch finds the new bytes and leaves the file alone.
object SteamPatches {
    private class Replacement(
        val relativePath: String,
        val from: ByteArray,
        val to: ByteArray,
    )

    private val byAppId: Map<Int, List<Replacement>> = mapOf(
        2080820 to listOf(
            // Platform already defaults to Windows. That store becomes Architecture = x86.
            Replacement(
                "SquadBlast/SquadBlast_Data/Managed/PhotonQuantum.dll",
                byteArrayOf(0x06, 0x16, 0x7d, 0xba.toByte(), 0x01, 0x00, 0x0a, 0x06, 0x2a),
                byteArrayOf(0x06, 0x18, 0x7d, 0x20, 0x04, 0x00, 0x0a, 0x06, 0x2a),
            ),
            // Skip the memory layout walk. It passes, but it blocks the frame thread
            // long enough for Photon to drop the public match.
            Replacement(
                "SquadBlast/SquadBlast_Data/Managed/quantum.code.dll",
                byteArrayOf(0x02, 0x7b, 0x4e, 0x0c, 0x00, 0x04, 0x2c, 0x7d),
                byteArrayOf(0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x2b, 0x7d),
            ),
            Replacement(
                "SquadBlast/SquadBlast_Data/Managed/quantum.code.dll",
                byteArrayOf(0x02, 0x7b, 0x4e, 0x0c, 0x00, 0x04, 0x2b, 0x7d),
                byteArrayOf(0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x2b, 0x7d),
            ),
        ),
    )

    fun apply(library: String, appId: Int) {
        val patches = byAppId[appId] ?: return
        for (patch in patches) replaceOnce(File(library, patch.relativePath), patch.from, patch.to)
    }

    private fun replaceOnce(file: File, from: ByteArray, to: ByteArray) {
        if (!file.isFile || from.size != to.size) return
        try {
            val bytes = file.readBytes()
            val at = indexOf(bytes, from)
            if (at < 0) return
            to.copyInto(bytes, at)
            file.writeBytes(bytes)
        } catch (error: Exception) {
            Log.w("WinlatorSteam", "Could not patch ${file.name}", error)
        }
    }

    private fun indexOf(data: ByteArray, needle: ByteArray): Int {
        if (needle.isEmpty() || needle.size > data.size) return -1
        val last = data.size - needle.size
        var i = 0
        while (i <= last) {
            var matches = true
            for (j in needle.indices) {
                if (data[i + j] != needle[j]) {
                    matches = false
                    break
                }
            }
            if (matches) return i
            i++
        }
        return -1
    }
}
