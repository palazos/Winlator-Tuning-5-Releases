package com.winlator.cmod.modules.ui

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.view.Gravity
import android.view.MenuItem
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path as ComposePath
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.winlator.cmod.R
import com.winlator.cmod.modules.ModuleUpdateWatch
import com.winlator.cmod.ui.library.LibraryTopIcon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val UpdateDotGreen = Color(0xFF43A047)
private const val UPDATE_DOT_COLOR = 0xFF43A047.toInt()

object TuningModulesEntry {
    const val MENU_ID = 0x544D // 'TM'

    @JvmStatic
    fun show(context: Context) {
        findActivity(context)?.let { TuningModulesDialog.show(it) }
    }

    @JvmStatic
    fun bindMenuItem(item: MenuItem, context: Context) {
        val base = ContextCompat.getDrawable(context, R.drawable.ui_ic_extension)?.mutate() ?: return
        if (ModuleUpdateWatch.pendingCount.value == 0) {
            item.icon = base
            return
        }
        val px = (8 * context.resources.displayMetrics.density).toInt().coerceAtLeast(1)
        val layers = LayerDrawable(arrayOf(base, UpdateDotDrawable()))
        layers.setLayerSize(1, px, px)
        layers.setLayerGravity(1, Gravity.TOP or Gravity.END)
        item.icon = layers
    }

    private fun findActivity(context: Context): ComponentActivity? {
        var current: Context? = context
        while (current is ContextWrapper) {
            if (current is ComponentActivity) return current
            current = current.baseContext
        }
        return null
    }
}

@Composable
fun ModuleUpdateMark(modifier: Modifier = Modifier, markSize: Dp = 14.dp) {
    Canvas(modifier.size(markSize)) { drawPath(updateArrowPath(size), UpdateDotGreen) }
}

private fun updateArrowPath(size: Size): ComposePath = ComposePath().apply {
    val w = size.width
    val h = size.height
    moveTo(w / 2f, 0f)
    lineTo(w, h * 0.42f)
    lineTo(w * 0.68f, h * 0.42f)
    lineTo(w * 0.68f, h)
    lineTo(w * 0.32f, h)
    lineTo(w * 0.32f, h * 0.42f)
    lineTo(0f, h * 0.42f)
    close()
}

@Composable
fun TuningModulesTopIcon() {
    val context = LocalContext.current
    val updates by ModuleUpdateWatch.pendingCount.collectAsState()
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { ModuleUpdateWatch.refresh(context) }
    }
    Box {
        LibraryTopIcon(Icons.Outlined.Extension, false) { TuningModulesEntry.show(context) }
        if (updates > 0) {
            Canvas(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 6.dp, end = 6.dp)
                    .size(8.dp)
            ) { drawCircle(UpdateDotGreen) }
        }
    }
}

/** Green update badge. Ignores toolbar tint so the dot stays green. */
private class UpdateDotDrawable : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = UPDATE_DOT_COLOR }

    override fun draw(canvas: Canvas) {
        val b = bounds
        canvas.drawCircle(b.exactCenterX(), b.exactCenterY(), b.width() / 2f, paint)
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
