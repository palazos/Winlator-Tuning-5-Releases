package com.winlator.cmod.stores

import android.content.Context
import androidx.annotation.DrawableRes

/** Resource ids baked into the module dex belong to the APK it was compiled
 *  against. Later app builds move them, so store icons are resolved by name. */
@DrawableRes
internal fun Context.hostDrawable(name: String, @DrawableRes fallback: Int): Int {
    val id = resources.getIdentifier(name, "drawable", packageName)
    return if (id != 0) id else fallback
}

@DrawableRes
internal fun Context.storeIcon(store: LudashiStore): Int = hostDrawable("ic_${store.id}", store.icon)
