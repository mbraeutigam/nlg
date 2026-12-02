package app.nlg.core.design

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import android.app.Activity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import android.view.View
import android.view.WindowInsetsController

/**
 * Material You: colors from the system design (from Android 12), otherwise the Material default colors.
 *
 * Design rule of the app: selected or active is always the primary color (in dark mode the light blue) with `onPrimary`,
 * never the muted `secondaryContainer`. That is why `secondaryContainer` points to the primary color here: Material
 * components with their own selection color (FilterChip, NavigationBar, tonal buttons …) follow the rule as well.
 */
@Composable
fun nlgColorScheme(dark: Boolean): ColorScheme {
    val base = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val context = LocalContext.current
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(secondaryContainer = base.primary, onSecondaryContainer = base.onPrimary)
}

/**
 * Theme of the app: system colors, light or dark like the system. If the user changes the system design, the app follows.
 * Controls take their colors only from MaterialTheme.colorScheme. [systemBars] = false for menus, dialogs and sheets
 * above the viewfinder: they live in their own windows or above the surface and must not change the viewfinder's status icons.
 */
@Composable
fun NlgTheme(systemBars: Boolean = true, content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    MaterialTheme(colorScheme = nlgColorScheme(dark), shapes = nlgShapes) {
        if (systemBars) BarIcons(lightBackground = !dark)
        content()
    }
}

/**
 * Viewfinder: always dark (the camera image should not be outshone by bright surfaces), accents from the system colors
 * in the dark variant.
 */
@Composable
fun ViewfinderTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = nlgColorScheme(dark = true), shapes = nlgShapes) {
        BarIcons(lightBackground = false)
        content()
    }
}

/**
 * Icons of the status and navigation bar matching the theme (dark on a light background). The innermost theme applies;
 * if it disappears (e.g. the factory closes), the previous state returns.
 */
@Composable
private fun BarIcons(lightBackground: Boolean) {
    val view = LocalView.current
    if (view.isInEditMode) return
    DisposableEffect(lightBackground) {
        val window = (view.context as? Activity)?.window
        // WindowInsetsController exists only from API 30 (minSdk 29); androidx.core is not on this module's classpath
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val controller = window?.insetsController
            val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            val before = controller?.systemBarsAppearance?.and(mask) ?: 0
            controller?.setSystemBarsAppearance(if (lightBackground) mask else 0, mask)
            onDispose { controller?.setSystemBarsAppearance(before, mask) }
        } else {
            val decor = window?.decorView
            @Suppress("DEPRECATION")
            val mask = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            fun set(flags: Int) {
                @Suppress("DEPRECATION")
                decor?.let { it.systemUiVisibility = (it.systemUiVisibility and mask.inv()) or flags }
            }
            @Suppress("DEPRECATION")
            val before = decor?.systemUiVisibility?.and(mask) ?: 0
            set(if (lightBackground) mask else 0)
            onDispose { set(before) }
        }
    }
}
