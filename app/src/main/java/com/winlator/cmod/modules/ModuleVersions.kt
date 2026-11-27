package com.winlator.cmod.modules

/** Compares `module.json` versions with the GitHub release tag (`v1.2.3` or `1.2.3`). */
object ModuleVersions {
    fun isNewer(remote: String, installed: String): Boolean {
        val left = parts(remote)
        val right = parts(installed)
        val count = maxOf(left.size, right.size)
        for (index in 0 until count) {
            val remotePart = left.getOrElse(index) { 0 }
            val installedPart = right.getOrElse(index) { 0 }
            if (remotePart != installedPart) return remotePart > installedPart
        }
        return false
    }

    private fun parts(version: String): List<Int> =
        version.trim().removePrefix("v").substringBefore('-').split('.')
            .map { it.toIntOrNull() ?: 0 }
}
