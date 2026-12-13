package com.dpsmpx.dpai.chatui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.res.Configuration
import android.os.Build
import android.view.WindowInsetsController
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dpsmpx.dpai.ui.AppPalette
import com.dpsmpx.dpai.ui.UiLook

/** Оформление общего дерева Compose, включая настройки редактора. */
val LocalStudioLook = staticCompositionLocalOf { UiLook() }

/** Настройка «Оформление» — файл [UiLook.PREFS], общий с пультом. */
object StudioAppearance {
    private fun prefs(context: Context): SharedPreferences = context.applicationContext.getSharedPreferences(UiLook.PREFS, Context.MODE_PRIVATE)

    fun read(context: Context): UiLook = UiLook.fromMap(prefs(context).all)

    fun write(context: Context, look: UiLook) = prefs(context).updateChatPreferences {
        look.toMap().forEach { (k, v) -> putString(k, v) }
    }

    private fun isSystemDark(context: Context): Boolean =
        context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    fun dark(context: Context): Boolean = read(context).dark(isSystemDark(context))

    /** Нативные окна используют те же нейтральные поверхности и выбранный акцент. */
    fun palette(context: Context, look: UiLook = read(context), systemDark: Boolean = isSystemDark(context)): AppPalette.Scheme {
        val dark = look.dark(systemDark)
        val adaptive = if (look.accent == UiLook.Accent.WALLPAPER && Build.VERSION.SDK_INT >= 31) {
            (if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)).primary.toArgb().toLong() and 0xffffffffL
        } else null
        return look.palette(systemDark, adaptive)
    }

    /** Текущее оформление; меняется сразу во всех открытых окнах приложения. */
    @Composable
    fun observe(): UiLook {
        val context = LocalContext.current.applicationContext
        var look by remember { mutableStateOf(read(context)) }
        DisposableEffect(context) {
            // Слушатель держится ссылкой: SharedPreferences хранит слабую.
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> look = read(context) }
            prefs(context).registerOnSharedPreferenceChangeListener(listener)
            onDispose { prefs(context).unregisterOnSharedPreferenceChangeListener(listener) }
        }
        return look
    }
}

private val baseTypography = Typography()
private val studioTypography = baseTypography.copy(
    titleMedium = baseTypography.titleMedium.copy(fontSize = 17.sp),
    bodyMedium = baseTypography.bodyMedium.copy(fontSize = 15.sp),
)
private val studioShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

/**
 * Тема всего приложения (`DPmetaApp:D-115`; D-145): нейтральные цвета прототипа и
 * акцент из «Оформления»; «Обои телефона» — цвета обоев (Android 12+, D-74); тема,
 * размер текста и плотность — оттуда же. Смысловые цвета — `toneColor` (`AppPalette`).
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun StudioTheme(content: @Composable () -> Unit) {
    val look = StudioAppearance.observe()
    val systemDark = isSystemInDarkTheme()
    val dark = look.dark(systemDark)
    val context = LocalContext.current
    val scheme = schemeOf(StudioAppearance.palette(context, look, systemDark), dark)
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            // Значки строки состояния — под выбранную тему, а не под тему телефона.
            view.context.activity()?.window?.let { w ->
                val bars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                w.insetsController?.setSystemBarsAppearance(if (dark) 0 else bars, bars)
            }
        }
    }
    val d = LocalDensity.current
    // Плотность сжимает dp, а размер текста — только sp: деление возвращает тексту выбранный размер.
    val density = Density(d.density * look.density.factor, d.fontScale * look.text.factor / look.density.factor)
    val original = androidx.compose.ui.platform.LocalViewConfiguration.current
    val minimum = (48f / look.density.factor).dp
    val config = remember(original, minimum) { object : androidx.compose.ui.platform.ViewConfiguration by original {
        override val minimumTouchTargetSize = androidx.compose.ui.unit.DpSize(minimum, minimum)
    } }
    CompositionLocalProvider(LocalDensity provides density, LocalStudioLook provides look,
        androidx.compose.ui.platform.LocalViewConfiguration provides config,
        androidx.compose.material3.LocalMinimumInteractiveComponentSize provides minimum) {
        MaterialTheme(colorScheme = scheme, typography = studioTypography, shapes = studioShapes, content = content)
    }
}

/** Цветовые роли общие для всех экранов, включая поверхности меню и диалогов. */
private fun schemeOf(p: AppPalette.Scheme, dark: Boolean): ColorScheme {
    fun c(v: Long) = Color(v)
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = c(p.primary), onPrimary = c(p.onPrimary), primaryContainer = c(p.primaryContainer), onPrimaryContainer = c(p.onPrimaryContainer),
        secondary = c(p.secondary), onSecondary = c(p.onSecondary), secondaryContainer = c(p.secondaryContainer), onSecondaryContainer = c(p.onSecondaryContainer),
        tertiary = c(p.tertiary), onTertiary = c(p.onTertiary), tertiaryContainer = c(p.tertiaryContainer), onTertiaryContainer = c(p.onTertiaryContainer),
        background = c(p.background), onBackground = c(p.onBackground), surface = c(p.surface), onSurface = c(p.onSurface),
        surfaceVariant = c(p.surfaceVariant), onSurfaceVariant = c(p.onSurfaceVariant), outline = c(p.outline), outlineVariant = c(p.outlineVariant),
        error = c(p.error), onError = c(p.onError), errorContainer = c(p.errorContainer), onErrorContainer = c(p.onErrorContainer),
        surfaceContainerLowest = c(p.surfaceContainerLowest), surfaceContainerLow = c(p.surfaceContainerLow), surfaceContainer = c(p.surfaceContainer),
        surfaceContainerHigh = c(p.surfaceContainerHigh), surfaceContainerHighest = c(p.surfaceContainerHighest),
        inverseSurface = c(p.inverseSurface), inverseOnSurface = c(p.inverseOnSurface), inversePrimary = c(p.inversePrimary),
        surfaceTint = c(p.primary), surfaceDim = c(p.background), surfaceBright = c(p.surfaceContainerLow),
    )
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}
