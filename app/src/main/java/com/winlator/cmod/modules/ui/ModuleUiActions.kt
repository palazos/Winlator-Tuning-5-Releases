package com.winlator.cmod.modules.ui

import android.content.Context
import com.winlator.cmod.modules.ModuleActions
import com.winlator.cmod.modules.ModuleRegistry

/**
 * Dispatches UI contribution ids from installed module manifests.
 * Handlers are registered by module bridges (see VpnBridge).
 */
object ModuleUiActions {
    const val SLOT_LIBRARY_TOOLBAR = "library.toolbar"

    @JvmStatic
    fun invoke(context: Context, contributionId: String) {
        if (!ModuleActions.invoke(context, contributionId)) {
            android.util.Log.w("TuningModules", "No action registered for $contributionId")
        }
    }

    @JvmStatic
    fun menuIdFor(contributionId: String): Int? =
        ModuleActions.menuIdFor(contributionId)
            ?: ModuleRegistry.contributionsFor(SLOT_LIBRARY_TOOLBAR)
                .firstOrNull { it.id == contributionId }
                ?.menuId
                ?.takeIf { it != 0 }

    @JvmStatic
    fun labelFor(contributionId: String): String? =
        ModuleActions.labelFor(contributionId)
            ?: ModuleRegistry.contributionsFor(SLOT_LIBRARY_TOOLBAR)
                .firstOrNull { it.id == contributionId }
                ?.label
}
