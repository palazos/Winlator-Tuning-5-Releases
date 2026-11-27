package com.winlator.cmod.modules

import android.content.Context
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/** How many installed modules have a newer release tag than their module.json. */
object ModuleUpdateWatch {
    private val pending = MutableStateFlow(0)
    val pendingCount: StateFlow<Int> = pending.asStateFlow()
    private val listeners = CopyOnWriteArrayList<Runnable>()
    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()

    @JvmStatic
    fun addListener(listener: Runnable) {
        listeners.add(listener)
    }

    @JvmStatic
    fun removeListener(listener: Runnable) {
        listeners.remove(listener)
    }

    @JvmStatic
    fun refreshAsync(context: Context) {
        val app = context.applicationContext
        executor.execute {
            val changed = refresh(app)
            if (changed) main.post { listeners.forEach { runCatching { it.run() } } }
        }
    }

    fun refresh(context: Context): Boolean = synchronized(lock) {
        val catalog = ModuleCatalog.entries.ifEmpty { ModuleCatalog.load() }
        if (catalog.isEmpty()) return false
        var count = 0
        for (entry in catalog) {
            val installed = ModuleStore.readManifest(context, entry.moduleId)?.version ?: continue
            val remote = ModuleReleaseMeta.fetch(entry)?.tagName ?: continue
            if (ModuleVersions.isNewer(remote, installed)) count++
        }
        val changed = pending.value != count
        pending.value = count
        changed
    }
}
