package app.nlg.core.design

import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * Pro mode on (docs/34 §8). `MainActivity` provides the value from the settings. Screens are better off receiving the
 * mode as a parameter; this one is for small parts deep in the tree.
 */
val LocalProMode = staticCompositionLocalOf { false }

/**
 * Switch "Einfach | Pro" (simple | pro) (docs/34 §2.1) with a sentence about the selected mode below it. Same in the viewfinder
 * menu and in the settings. Test tags `mode_simple`, `mode_pro`.
 */
@Composable
fun ModeSwitch(pro: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val simpleLabel = stringResource(R.string.mode_simple)
    val proLabel = stringResource(R.string.mode_pro)
    Column(modifier.fillMaxWidth()) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            for ((i, isPro) in listOf(false, true).withIndex()) {
                val label = if (isPro) proLabel else simpleLabel
                // SegmentedButton announces "selected" itself
                val described = stringResource(R.string.mode_state, label)
                SegmentedButton(
                    selected = pro == isPro,
                    onClick = { if (pro != isPro) onChange(isPro) },
                    shape = SegmentedButtonDefaults.itemShape(i, 2),
                    modifier = Modifier.testTag(if (isPro) "mode_pro" else "mode_simple")
                        .semantics { contentDescription = described },
                ) { Text(label) }
            }
        }
        Text(stringResource(if (pro) R.string.mode_pro_desc else R.string.mode_simple_desc),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = NlgSpacing.S))
    }
}

/**
 * Start of the camera session from the lock screen in milliseconds, null = normal app.
 * Older photos must not become visible there.
 */
val LocalSecureSince = androidx.compose.runtime.staticCompositionLocalOf<Long?> { null }

/**
 * Switching between simple and pro (docs/34 §2.3), the same everywhere: [write] stores the new mode, then a haptic tick
 * when Pro turns on and a note with undo on [snackbar]. The returned function takes the target mode and an optional
 * note; null means "Pro-Modus an" or "Einfacher Modus an".
 */
@Composable
fun rememberModeSwitch(snackbar: SnackbarHostState, write: (pro: Boolean) -> Unit): (toPro: Boolean, message: String?) -> Unit {
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val proOn = stringResource(R.string.mode_pro_on)
    val simpleOn = stringResource(R.string.mode_simple_on)
    val undo = stringResource(R.string.mode_undo)
    val store by rememberUpdatedState(write)
    return remember(snackbar) {
        { toPro, message ->
            store(toPro)
            if (toPro && Build.VERSION.SDK_INT >= 30) view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            scope.launch {
                snackbar.currentSnackbarData?.dismiss()
                val r = snackbar.showSnackbar(message ?: if (toPro) proOn else simpleOn, undo, duration = SnackbarDuration.Short)
                if (r == SnackbarResult.ActionPerformed) store(!toPro)
            }
        }
    }
}
