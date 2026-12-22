package app.nlg.core.lookui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.nlg.core.design.nlgSliderColors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Control with a neutral position [neutral] (e.g. brightness 0, strength 100 %): if it is not at the edge, the
 * track fills from the neutral position to the thumb instead of from the left edge, and a mark shows the neutral position. This way
 * a value in the middle does not look like "half". If it is at the edge or missing, it is an ordinary control.
 * Colors from [nlgSliderColors].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NeutralSlider(value: Float, onValueChange: (Float) -> Unit, valueRange: ClosedFloatingPointRange<Float>,
                           neutral: Float?, modifier: Modifier = Modifier, steps: Int = 0,
                           onValueChangeFinished: (() -> Unit)? = null) {
    val colors = nlgSliderColors()
    val span = valueRange.endInclusive - valueRange.start
    val fraction = neutral?.takeIf { span > 0f }?.let { (it - valueRange.start) / span }
        ?.takeIf { it > EDGE && it < 1f - EDGE }
    // Build the state as Material 3 does for a value-based slider.
    // The caller's value is set again on every recomposition.
    val state = remember(steps, valueRange) { SliderState(value, steps, valueRange) }
    state.value = value
    Slider(state = state, onValueChange = onValueChange, modifier = modifier, colors = colors,
        onValueChangeFinished = onValueChangeFinished,
        track = { s -> if (fraction == null) SliderDefaults.Track(s, colors = colors) else NeutralTrack(s, fraction, colors) })
}

/** A neutral position closer than this to the edge counts as "at the edge" (ordinary control). */
private const val EDGE = 0.01f

/**
 * Track as in Material 3 (16 dp tall, gap around the thumb), but active only between neutral position and thumb;
 * plus the mark of the neutral position and, for steps, the dots of the steps.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NeutralTrack(state: SliderState, neutral: Float, colors: SliderColors) {
    Canvas(Modifier.fillMaxWidth().height(16.dp)) {
        val rtl = layoutDirection == LayoutDirection.Rtl
        fun x(f: Float) = (if (rtl) 1f - f else f) * size.width
        val h = size.height
        val v = x(state.coercedValueAsFraction)
        val n = x(neutral)
        val gap = 8.dp.toPx()  // half the thumb width (2 dp) and gap (6 dp) as in Material 3
        val outer = CornerRadius(h / 2)
        val inner = CornerRadius(2.dp.toPx())
        // Inactive track left and right of the thumb
        if (v - gap > 0f) drawRoundRect(colors.inactiveTrackColor, Offset.Zero, Size(v - gap, h), outer)
        if (v + gap < size.width) drawRoundRect(colors.inactiveTrackColor, Offset(v + gap, 0f), Size(size.width - v - gap, h), outer)
        // Active from the neutral position to just before the thumb
        val lo = if (v > n) n else v + gap
        val hi = if (v > n) v - gap else n
        if (hi > lo) drawRoundRect(colors.activeTrackColor, Offset(lo, 0f), Size(hi - lo, h), inner)
        // Dots of the steps, on the active stretch in the color for "active"
        if (state.steps > 0) {
            val r = 2.dp.toPx()
            for (i in 0..state.steps + 1) {
                val t = x(i / (state.steps + 1f))
                if (abs(t - v) < gap + r) continue
                val on = t >= min(n, v) && t <= max(n, v)
                drawCircle(if (on) colors.activeTickColor else colors.inactiveTickColor, r, Offset(t, h / 2))
            }
        }
        // Mark of the neutral position, slightly higher than the track; hidden by the thumb when it is there
        if (abs(n - v) > gap) {
            val w = 3.dp.toPx()
            val extra = 4.dp.toPx()
            drawRoundRect(colors.activeTrackColor, Offset(n - w / 2, -extra), Size(w, h + 2 * extra), CornerRadius(w / 2))
        }
    }
}
