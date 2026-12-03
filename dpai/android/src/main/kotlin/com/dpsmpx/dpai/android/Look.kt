package com.dpsmpx.dpai.android

import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.core.graphics.drawable.toDrawable
import com.dpsmpx.dpai.chatui.LocalStudioLook
import com.dpsmpx.dpai.chatui.StudioAppearance
import com.dpsmpx.dpai.ui.AppPalette

/** Применение ролей студии к нативным окнам, меню и контролам. */
object Looks {
    // Цвета сохраняют отключение, нажатие и клавиатурный фокус нативных контролов.
    private val nativeStates = arrayOf(
        intArrayOf(android.R.attr.state_enabled, android.R.attr.state_pressed),
        intArrayOf(android.R.attr.state_enabled, android.R.attr.state_focused),
        intArrayOf(android.R.attr.state_enabled, android.R.attr.state_selected),
        intArrayOf(android.R.attr.state_enabled), intArrayOf(),
    )
    private fun nativeInk(p: AppPalette.Scheme, normal: Long) = android.content.res.ColorStateList(nativeStates,
        intArrayOf(p.onPrimaryContainer.toInt(), p.onPrimaryContainer.toInt(), p.primary.toInt(), normal.toInt(),
            androidx.core.graphics.ColorUtils.setAlphaComponent(normal.toInt(), 97)))
    private fun nativeSurface(p: AppPalette.Scheme) = android.content.res.ColorStateList(nativeStates,
        intArrayOf(p.primaryContainer.toInt(), p.primaryContainer.toInt(), p.surfaceContainerHigh.toInt(),
            p.surfaceContainerHigh.toInt(), p.surfaceContainerHigh.toInt()))

    /** Нативные элементы: значения/выделение и обработчики не пересоздаются. */
    fun styleNative(view: android.view.View, palette: AppPalette.Scheme) {
        if (view is TerminalView) { view.applyPalette(palette); return }
        if (view is android.widget.TextView) {
            view.setTextColor(nativeInk(palette, palette.onSurface))
            view.setHintTextColor(palette.onSurfaceVariant.toInt())
        }
        if (view is android.widget.EditText) {
            view.backgroundTintList = android.content.res.ColorStateList.valueOf(palette.primary.toInt())
        } else if (view.background != null) {
            // Сохраняем форму, ripple и состояния фокуса исходного drawable.
            view.backgroundTintList = nativeSurface(palette)
        }
        if (view is android.view.ViewGroup) for (i in 0 until view.childCount) styleNative(view.getChildAt(i), palette)
    }

    fun nativeContext(context: Context): Context = android.view.ContextThemeWrapper(context,
        if (StudioAppearance.dark(context)) android.R.style.Theme_Material else android.R.style.Theme_Material_Light)

    fun styleDialog(dialog: android.app.AlertDialog) {
        val palette = StudioAppearance.palette(dialog.context)
        dialog.window?.apply {
            setBackgroundDrawable(palette.surfaceContainerHigh.toInt().toDrawable())
            styleNative(decorView, palette)
        }
        for (which in listOf(android.content.DialogInterface.BUTTON_POSITIVE, android.content.DialogInterface.BUTTON_NEGATIVE, android.content.DialogInterface.BUTTON_NEUTRAL)) {
            dialog.getButton(which)?.setTextColor(nativeInk(palette, palette.primary))
        }
    }
}

/** Смысловые цвета и нативный редактор следуют выбранной теме, включая чёрную. */
@Composable internal fun appDark(): Boolean = LocalStudioLook.current.dark(isSystemInDarkTheme())
