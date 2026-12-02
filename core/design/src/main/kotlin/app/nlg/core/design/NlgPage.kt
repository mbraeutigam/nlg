package app.nlg.core.design

import androidx.compose.ui.unit.sp
import androidx.compose.material3.LocalTextStyle
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.background
import androidx.compose.ui.semantics.heading
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/**
 * Scaffold of every subpage (docs/28 §3.1): Material top bar with a back arrow on the left and the title, insets of the
 * system bars handled correctly. [content] gets the inner padding below the top bar.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NlgPage(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
    snackbarHost: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        modifier = modifier,
        snackbarHost = snackbarHost,
        topBar = {
            TopAppBar(
                title = {
                    // Long titles such as "Entwicklungsraum" (development space) shrink instead of being cut off.
                    Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, autoSize = TextAutoSize.StepBased(
                        minFontSize = 16.sp, maxFontSize = LocalTextStyle.current.fontSize))
                },
                navigationIcon = { BackButton(onBack) },
                actions = actions,
            )
        },
        content = content,
    )
}

/** Back arrow (48 dp touch target), mirrored for right-to-left. Test tag `back`. */
@Composable
fun BackButton(onBack: () -> Unit) {
    val label = stringResource(R.string.common_back)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val color = MaterialTheme.colorScheme.onSurface
    IconButton(onClick = onBack, modifier = Modifier.testTag("back").semantics { contentDescription = label }) {
        Canvas(Modifier.size(24.dp)) {
            val s = size.minDimension
            val w = s * 0.09f
            fun x(v: Float) = if (rtl) s - v else v
            val tip = Offset(x(s * 0.2f), s * 0.5f)
            drawLine(color, tip, Offset(x(s * 0.82f), s * 0.5f), w, StrokeCap.Round)
            drawLine(color, tip, Offset(x(s * 0.48f), s * 0.22f), w, StrokeCap.Round)
            drawLine(color, tip, Offset(x(s * 0.48f), s * 0.78f), w, StrokeCap.Round)
        }
    }
}

/** Marks a section title as a heading so that TalkBack can jump between sections. */
fun Modifier.asHeading(): Modifier = semantics { heading() }

/**
 * Shared bar "Gelöscht … Rückgängig" (deleted … undo) for the gallery and My Presets. Test tags `undo_bar` (bar) and `undo`
 * (button). The caller controls the time after which the bar disappears.
 */
@Composable
fun NlgUndoBar(message: String, onUndo: () -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth().clip(NlgShapes.M).background(cs.surfaceContainerHighest)
        .padding(horizontal = NlgSpacing.L, vertical = NlgSpacing.XS).testTag("undo_bar"),
        verticalAlignment = Alignment.CenterVertically) {
        Text(message, color = cs.onSurface, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        TextButton(onClick = onUndo, modifier = Modifier.testTag("undo")) { Text(stringResource(R.string.mode_undo)) }
    }
}
