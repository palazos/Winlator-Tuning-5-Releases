package com.winlator.cmod.modules

import android.content.Context

/**
 * Generic contribution actions registered by loaded modules (or thin bridges).
 * The product shell only knows contribution ids from module.json.
 */
object ModuleActions {
    data class Handler(
        val menuId: Int,
        val label: String,
        val invoke: (Context) -> Unit
    )

    private val handlers = LinkedHashMap<String, Handler>()

    @JvmStatic
    @Synchronized
    fun register(contributionId: String, menuId: Int, label: String, invoke: (Context) -> Unit) {
        handlers[contributionId] = Handler(menuId, label, invoke)
    }

    @JvmStatic
    @Synchronized
    fun unregister(contributionId: String) {
        handlers.remove(contributionId)
    }

    @JvmStatic
    @Synchronized
    fun invoke(context: Context, contributionId: String): Boolean {
        val handler = handlers[contributionId] ?: return false
        handler.invoke(context)
        return true
    }

    @JvmStatic
    @Synchronized
    fun menuIdFor(contributionId: String): Int? = handlers[contributionId]?.menuId

    @JvmStatic
    @Synchronized
    fun labelFor(contributionId: String): String? = handlers[contributionId]?.label
}
