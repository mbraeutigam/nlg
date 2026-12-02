package app.nlg.feature.viewfinder

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.testTag
import app.nlg.core.engine.NlgEngine
import app.nlg.core.design.ModeSwitch
import app.nlg.core.settings.UiMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Viewfinder menu: switch Simple | Pro, gallery, development space, My presets, settings, About NLG. The app starts in the viewfinder; everything
 * else is reached from here. Technical items (camera report, engine state) are under Settings → For developers.
 */
@Composable
internal fun ViewfinderMenu(pro: Boolean, onMode: (Boolean) -> Unit, onDismiss: () -> Unit, onSettings: () -> Unit,
                            onGallery: () -> Unit, onPresets: () -> Unit, onDarkroom: () -> Unit,
                            proOptions: @Composable () -> Unit = {}) {
    var about by remember { mutableStateOf(false) }
    if (about) {
        AboutDialog(onDismiss = onDismiss)
        return
    }
    // Bottom sheet instead of dialog (docs/28 §3.5): always dark like the viewfinder, reachable with the thumb
    SystemBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(bottom = 16.dp).testTag("viewfinder_menu")) {
            // Switch at the very top (docs/34 §2.1); the menu thus also shows which mode applies. Not on the lock
            // screen: a locked phone must not change the stored mode.
            val locked = app.nlg.core.design.LocalSecureSince.current != null
            if (UiMode.SWITCH_VISIBLE && !locked) ModeSwitch(pro, onMode, Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
            // Capture techniques that do not fit into the header (double exposure, roll), only in Pro
            if (pro) {
                Spacer(Modifier.height(4.dp))
                proOptions()
                HorizontalDivider(Modifier.padding(horizontal = 24.dp, vertical = 4.dp))
            }
            Spacer(Modifier.height(8.dp))
            MenuRow(stringResource(R.string.viewfinder_menu_gallery), { drawPicture(it) }) { onDismiss(); onGallery() }
            MenuRow(stringResource(R.string.viewfinder_menu_darkroom), { drawDarkroom(it) }) { onDismiss(); onDarkroom() }
            MenuRow(stringResource(R.string.viewfinder_menu_presets), { drawStack(it) }) { onDismiss(); onPresets() }
            MenuRow(stringResource(R.string.viewfinder_settings), { drawGear(it) }) { onDismiss(); onSettings() }
            MenuRow(stringResource(R.string.about_title), { drawInfo(it) }) { about = true }
        }
    }
}

@Composable
private fun MenuRow(label: String, icon: DrawScope.(Color) -> Unit, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 24.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Start) {
        Canvas(Modifier.size(24.dp)) { icon(cs.onSurface) }
        Spacer(Modifier.width(20.dp))
        Text(label, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.titleMedium)
    }
}

/** Row with icon, label and current value on the right (double exposure, roll); tapping opens the selection. */
@Composable
internal fun MenuValueRow(label: String, value: String, icon: DrawScope.(Color) -> Unit, tag: String, clickLabel: String,
                          modifier: Modifier = Modifier, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth().clickable(onClickLabel = clickLabel, onClick = onClick).testTag(tag)
        .padding(horizontal = 24.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(24.dp)) { icon(cs.onSurface) }
        Spacer(Modifier.width(20.dp))
        Text(label, color = cs.onSurface, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        Text(value, color = cs.onSurfaceVariant, style = MaterialTheme.typography.titleMedium)
    }
}

/** Two offset frames (double exposure). */
internal fun DrawScope.drawDouble(color: Color) {
    val s = size.minDimension
    val w = s * 0.09f
    drawRoundRect(color, Offset(s * 0.08f, s * 0.12f), Size(s * 0.58f, s * 0.5f),
        androidx.compose.ui.geometry.CornerRadius(s * 0.08f), style = Stroke(w))
    drawRoundRect(color, Offset(s * 0.34f, s * 0.38f), Size(s * 0.58f, s * 0.5f),
        androidx.compose.ui.geometry.CornerRadius(s * 0.08f), style = Stroke(w))
}

/** Film canister with tongue (roll). */
internal fun DrawScope.drawCanister(color: Color) {
    val s = size.minDimension
    val w = s * 0.09f
    drawRoundRect(color, Offset(s * 0.12f, s * 0.14f), Size(s * 0.36f, s * 0.72f),
        androidx.compose.ui.geometry.CornerRadius(s * 0.1f), style = Stroke(w))
    drawLine(color, Offset(s * 0.48f, s * 0.36f), Offset(s * 0.88f, s * 0.36f), strokeWidth = w, cap = StrokeCap.Round)
    drawLine(color, Offset(s * 0.48f, s * 0.68f), Offset(s * 0.88f, s * 0.68f), strokeWidth = w, cap = StrokeCap.Round)
    drawLine(color, Offset(s * 0.88f, s * 0.36f), Offset(s * 0.88f, s * 0.68f), strokeWidth = w, cap = StrokeCap.Round)
}

/** Image with mountain (gallery). */
/** Three sliders (development space). */
private fun DrawScope.drawDarkroom(color: Color) {
    val s = size.minDimension
    val w = s * 0.09f
    for ((i, k) in listOf(0.3f, 0.65f, 0.45f).withIndex()) {
        val y = s * (0.22f + i * 0.28f)
        drawLine(color, Offset(s * 0.1f, y), Offset(s * 0.9f, y), strokeWidth = w, cap = StrokeCap.Round)
        drawCircle(color, s * 0.11f, Offset(s * k, y))
    }
}

private fun DrawScope.drawPicture(color: Color) {
    val s = size.minDimension
    val w = s * 0.09f
    drawRoundRect(color, Offset(s * 0.08f, s * 0.16f), Size(s * 0.84f, s * 0.68f),
        androidx.compose.ui.geometry.CornerRadius(s * 0.1f), style = Stroke(w))
    drawLine(color, Offset(s * 0.2f, s * 0.7f), Offset(s * 0.42f, s * 0.44f), strokeWidth = w, cap = StrokeCap.Round)
    drawLine(color, Offset(s * 0.42f, s * 0.44f), Offset(s * 0.6f, s * 0.62f), strokeWidth = w, cap = StrokeCap.Round)
    drawLine(color, Offset(s * 0.6f, s * 0.62f), Offset(s * 0.68f, s * 0.54f), strokeWidth = w, cap = StrokeCap.Round)
    drawLine(color, Offset(s * 0.68f, s * 0.54f), Offset(s * 0.8f, s * 0.7f), strokeWidth = w, cap = StrokeCap.Round)
    drawCircle(color, s * 0.07f, Offset(s * 0.7f, s * 0.34f))
}

/** Three cards on top of each other (presets). */
private fun DrawScope.drawStack(color: Color) {
    val s = size.minDimension
    val w = s * 0.09f
    for (i in 0 until 3) {
        val inset = s * (0.08f + i * 0.08f)
        drawRoundRect(color, Offset(inset, s * (0.14f + i * 0.2f)), Size(s - 2 * inset, s * 0.34f),
            androidx.compose.ui.geometry.CornerRadius(s * 0.08f), style = Stroke(w))
    }
}

/** Circle with "i" (About NLG). */
private fun DrawScope.drawInfo(color: Color) {
    val s = size.minDimension
    val w = s * 0.09f
    drawCircle(color, s * 0.42f, Offset(s / 2, s / 2), style = Stroke(w))
    drawLine(color, Offset(s / 2, s * 0.45f), Offset(s / 2, s * 0.72f), strokeWidth = w, cap = StrokeCap.Round)
    drawCircle(color, w * 0.75f, Offset(s / 2, s * 0.3f))
}
