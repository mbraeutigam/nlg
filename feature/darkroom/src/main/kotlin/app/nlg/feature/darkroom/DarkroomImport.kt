package app.nlg.feature.darkroom

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.nlg.core.design.NlgPage

/** MIME types under which Android lists DNG files. */
val DNG_MIME_TYPES = arrayOf("image/x-adobe-dng", "image/dng", "image/x-dng")

/** System file picker for a DNG or photo; the returned call opens it, [onPick] receives the chosen file. */
@Composable
fun rememberDngPicker(onPick: (Uri) -> Unit): () -> Unit {
    val pick by rememberUpdatedState(onPick)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(pick) }
    return { launcher.launch(DNG_MIME_TYPES + "image/*") }  // also finished photos (adopted as linear DNG)
}

/**
 * Development space without a photo (no capture yet, or a DNG is being adopted): hint and "DNG importieren" (import DNG).
 */
@Composable
fun DarkroomEmptyScreen(onBack: () -> Unit, importing: Boolean, onImport: (Uri) -> Unit) {
    val pick = rememberDngPicker(onImport)
    NlgPage(stringResource(R.string.darkroom_title), onBack) { inner ->
        Column(Modifier.fillMaxSize().padding(inner).padding(32.dp), verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally) {
            if (importing) {
                CircularProgressIndicator(Modifier.testTag("darkroom_importing"))
            } else {
                Text(stringResource(R.string.darkroom_empty), style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(onClick = pick, modifier = Modifier.padding(top = 24.dp).testTag("darkroom_import_dng")) {
                    Text(stringResource(R.string.darkroom_import_dng))
                }
            }
        }
    }
}
