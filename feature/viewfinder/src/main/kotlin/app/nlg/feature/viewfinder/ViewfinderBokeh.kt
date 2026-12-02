package app.nlg.feature.viewfinder

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.nlg.core.media.BokehLens
import app.nlg.core.models.ModelStore
import app.nlg.core.lookui.BokehLensPicker
import app.nlg.core.lookui.BokehOff
import app.nlg.core.lookui.BokehOffTile
import app.nlg.core.lookui.bokehLensLabel
import app.nlg.core.design.HeaderChip
import app.nlg.core.lookui.bokehLensHint
import java.util.Locale
import app.nlg.core.lookui.R as LookuiR

/** Bokeh in the viewfinder (docs/35 K6): lens character and aperture; focus is the viewfinder's focus point or the center. */
data class ViewfinderBokeh(val lens: String = BokehLens.CLEAR.id, val fNumber: Double = 2.0)

/** Apertures to choose from in the viewfinder (excerpt of [BokehLens.F_NUMBERS]). */
private val VIEWFINDER_STOPS = listOf(1.4, 2.0, 2.8, 4.0)

/**
 * Chip "Bokeh" in the header (Pro). A tap opens a sheet with "Aus" (off), the lens selection in groups with
 * core images (the same as in the darkroom, docs/42 §6.5) and the aperture. Without a loaded depth model there is
 * only a hint besides "Aus" (off) (the model is loaded in the settings).
 */
@Composable
internal fun BokehChip(c: ViewfinderController) {
    val b = c.bokeh
    var open by rememberSaveable { mutableStateOf(false) }
    // Always the value: "Bokeh aus" (bokeh off) or name of the shape with aperture
    val text = b?.let { v ->
        val name = BokehLens.of(v.lens)?.let { bokehLensLabel(it) } ?: stringResource(R.string.bokeh_chip)
        stringResource(R.string.bokeh_chip_lens, name, stopLabel(v.fNumber))
    } ?: stringResource(R.string.bokeh_chip_off)
    HeaderChip(text, onClick = { open = true }, Modifier.testTag("bokeh_chip"), active = b != null,
        onClickLabel = stringResource(R.string.bokeh_choose))
    if (open) BokehSheet(c) { open = false }
}

/** Sheet for the chip: off, lens, aperture. Every choice applies immediately in the viewfinder; the sheet stays open until one closes it. */
@Composable
private fun BokehSheet(c: ViewfinderController, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val b = c.bokeh
    // Ask when opening: the model may have been loaded in the meantime
    val ready = remember { ModelStore.get(context).isReady(ModelStore.DEPTH) }
    // Half height without dimming: the viewfinder above shows every choice immediately
    SystemPreviewSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.bokeh_chip), style = MaterialTheme.typography.titleLarge)
            val offLabel = stringResource(R.string.bokeh_off)
            if (!ready) {
                BokehOffTile(b == null, offLabel, "bokeh_vf_off") { c.bokeh = null }
                Text(stringResource(R.string.bokeh_needs_model), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                return@Column
            }
            BokehLensPicker(selected = b?.lens, tagPrefix = "bokeh_vf_", off = BokehOff(offLabel, b == null) { c.bokeh = null }) { lens ->
                c.bokeh = (b ?: ViewfinderBokeh()).copy(lens = lens.id)
            }
            val lens = BokehLens.of(b?.lens)
            if (lens != null) {
                bokehLensHint(lens)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                // Fine masks (sieve, grid, onion rings) are not resolved by the viewfinder's small core (docs/42 §6.3)
                if (lens.simplifiedInViewfinder) Text(stringResource(LookuiR.string.darkroom_bokeh_simplified),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (f in VIEWFINDER_STOPS) {
                    FilterChip(selected = b?.fNumber == f, onClick = { c.bokeh = (b ?: ViewfinderBokeh()).copy(fNumber = f) },
                        label = { Text(stringResource(LookuiR.string.darkroom_bokeh_aperture, stopLabel(f))) },
                        modifier = Modifier.testTag("bokeh_vf_f_" + stopLabel(f)))
                }
            }
        }
    }
}

/** "2", "1,4" … (decimal separator follows the app language). */
private fun stopLabel(f: Double): String =
    if (f % 1.0 == 0.0) f.toInt().toString() else String.format(Locale.getDefault(), "%.1f", f)
