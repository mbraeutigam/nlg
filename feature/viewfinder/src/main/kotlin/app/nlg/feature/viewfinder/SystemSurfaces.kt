package app.nlg.feature.viewfinder

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import app.nlg.core.design.nlgColorScheme
import app.nlg.core.design.nlgShapes

/*
 * Menus, dialogs and sheets that open above the viewfinder are always dark (docs/28 Ü7, docs/34 §7, since 2026-11-21):
 * bright surfaces above the dark viewfinder would disturb the judgment of the image. Full-screen pages that replace the
 * viewfinder (settings, gallery, development space, factory …) continue to follow the system.
 */

/**
 * Dark variant of the system colors (Material You is kept) for everything above the viewfinder. Menu, dialog and sheet
 * open their own windows and take over the caller's theme; the frame makes them dark even if the
 * caller lies outside ViewfinderTheme. The viewfinder's status icons stay untouched.
 */
@Composable
internal fun ViewfinderSurfaceTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = nlgColorScheme(dark = true), shapes = nlgShapes, content = content)

/** Light icons in status and navigation bar behind the sheet, matching the dark surface. */
@OptIn(ExperimentalMaterial3Api::class)
private val darkSheetProperties = ModalBottomSheetProperties(isAppearanceLightStatusBars = false,
    isAppearanceLightNavigationBars = false)

@Composable
internal fun SystemDropdownMenu(expanded: Boolean, onDismissRequest: () -> Unit, content: @Composable ColumnScope.() -> Unit) =
    ViewfinderSurfaceTheme { DropdownMenu(expanded = expanded, onDismissRequest = onDismissRequest, content = content) }

@Composable
internal fun SystemAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
) = ViewfinderSurfaceTheme {
    AlertDialog(onDismissRequest = onDismissRequest, confirmButton = confirmButton, dismissButton = dismissButton,
        title = title, text = text)
}

/**
 * Sheet for a choice that takes effect immediately in the viewfinder (bokeh): at most half as tall as the screen, without
 * dimming, the content scrolls. This way the viewfinder image stays visible above and shows the choice right away.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SystemPreviewSheet(onDismissRequest: () -> Unit, content: @Composable ColumnScope.() -> Unit) = ViewfinderSurfaceTheme {
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.5f).dp
    ModalBottomSheet(onDismissRequest = onDismissRequest, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        scrimColor = Color.Transparent, properties = darkSheetProperties) {
        Column(Modifier.heightIn(max = maxHeight).verticalScroll(rememberScrollState()), content = content)
    }
}

/** Dark sheet above the viewfinder, opened fully right away (no narrow strip, docs/28 §2.10). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SystemBottomSheet(onDismissRequest: () -> Unit, content: @Composable ColumnScope.() -> Unit) = ViewfinderSurfaceTheme {
    ModalBottomSheet(onDismissRequest = onDismissRequest, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        properties = darkSheetProperties, content = content)
}
