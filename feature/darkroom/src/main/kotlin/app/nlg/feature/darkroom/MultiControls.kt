package app.nlg.feature.darkroom

import app.nlg.core.design.asHeading
import app.nlg.core.design.nlgSliderColors
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import app.nlg.core.media.ExposurePose
import app.nlg.core.media.Recipe
import java.util.Locale
import kotlin.math.ln

/** Weighting (EV last − earlier) and position of a multiple exposure in the darkroom (docs/26 §6). */
internal data class MultiState(val balance: Float, val pose: ExposurePose, val count: Int) {
    /** EV of the last and the earlier exposures; mean −log2 n. */
    fun evs(): Pair<Double, Double> {
        val base = -ln(count.toDouble()) / ln(2.0)
        return (base + balance / 2.0) to (base - balance / 2.0)
    }

    /** Recipe with these values (position only with exactly one earlier exposure). */
    fun apply(r: Recipe): Recipe {
        val (last, others) = evs()
        return r.copy(exposureEv = last, exposures = r.exposures.map { e ->
            val p = if (r.exposures.size == 1) pose else ExposurePose.of(e)
            p.toRecipe(e.file, others, e.shutterS, e.source)
        })
    }

    companion object {
        fun of(r: Recipe): MultiState? {
            if (r.exposures.isEmpty()) return null
            val others = r.exposures.first().ev
            val b = if (r.exposureEv != null && others != null) (r.exposureEv!! - others).toFloat() else 0f
            return MultiState(b, ExposurePose.of(r.exposures.first()), r.exposures.size + 1)
        }
    }
}

@Composable
internal fun MultiControls(m: MultiState, onChange: (MultiState) -> Unit) {
    Text(stringResource(R.string.darkroom_multi), style = MaterialTheme.typography.titleSmall, modifier = Modifier.asHeading())
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.darkroom_multi_balance, m.balance), style = MaterialTheme.typography.bodySmall)
    }
    Slider(m.balance, { onChange(m.copy(balance = kotlin.math.round(it * 4f) / 4f)) }, colors = nlgSliderColors(), valueRange = -2f..2f,
        modifier = Modifier.testTag("darkroom_multi_balance"))
    if (m.count != 2) return  // position only with one earlier exposure
    val p = m.pose
    fun fmt(v: Double) = String.format(Locale.getDefault(), "%+.0f %%", v * 100)
    Text(stringResource(R.string.darkroom_multi_dx, fmt(p.dx)), style = MaterialTheme.typography.bodySmall)
    Slider(p.dx.toFloat(), { onChange(m.copy(pose = p.copy(dx = it.toDouble()))) }, colors = nlgSliderColors(), valueRange = -0.5f..0.5f)
    Text(stringResource(R.string.darkroom_multi_dy, fmt(p.dy)), style = MaterialTheme.typography.bodySmall)
    Slider(p.dy.toFloat(), { onChange(m.copy(pose = p.copy(dy = it.toDouble()))) }, colors = nlgSliderColors(), valueRange = -0.5f..0.5f)
    Text(stringResource(R.string.darkroom_multi_rot, p.rotDeg), style = MaterialTheme.typography.bodySmall)
    Slider(p.rotDeg.toFloat(), { onChange(m.copy(pose = p.copy(rotDeg = kotlin.math.round(it).toDouble()))) },
        colors = nlgSliderColors(), valueRange = -180f..180f)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.darkroom_multi_mirror), style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f))
        Switch(checked = p.mirror, onCheckedChange = { onChange(m.copy(pose = p.copy(mirror = it))) })
    }
}
