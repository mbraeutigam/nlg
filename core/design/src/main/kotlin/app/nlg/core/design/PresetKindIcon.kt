package app.nlg.core.design

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Width of the icon before a preset name including the gap to the text (for width calculations, e.g. in the carousel). */
val PRESET_KIND_ICON = 14.dp
val PRESET_KIND_GAP = 6.dp

/**
 * Kind of the preset before the name (docs/15 §4): lock = factory preset (stays unchanged, saving creates a copy),
 * person = own preset. Drawn like the other icons, no icon pack.
 */
@Composable
fun PresetKindIcon(user: Boolean, color: Color, modifier: Modifier = Modifier, size: Dp = PRESET_KIND_ICON) {
    Canvas(modifier.size(size)) {
        val s = this.size.minDimension
        val w = s * 0.11f
        if (user) {
            drawCircle(color, s * 0.2f, Offset(s / 2, s * 0.3f))
            // Shoulders: half ellipse at the bottom
            drawArc(color, 180f, 180f, useCenter = true, topLeft = Offset(s * 0.14f, s * 0.58f), size = Size(s * 0.72f, s * 0.7f))
        } else {
            drawRoundRect(color, topLeft = Offset(s * 0.16f, s * 0.44f), size = Size(s * 0.68f, s * 0.5f),
                cornerRadius = CornerRadius(s * 0.1f))
            drawArc(color, 180f, 180f, useCenter = false, topLeft = Offset(s * 0.3f, s * 0.1f), size = Size(s * 0.4f, s * 0.6f),
                style = Stroke(w))
        }
    }
}

/** Confirmation before overwriting an own preset with the same name (docs/15 §4). */
@Composable
fun OverwritePresetDialog(name: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.preset_overwrite_title, name)) },
        text = { Text(stringResource(R.string.preset_overwrite_text)) },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.testTag("preset_overwrite_confirm")) {
                Text(stringResource(R.string.preset_overwrite))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } })
}
