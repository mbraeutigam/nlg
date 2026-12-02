package app.nlg.core.design

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.Composable

/**
 * Colors for all Material sliders of the app. The theme sets `secondaryContainer` to the primary color (selection rule in
 * [nlgColorScheme]); but Material uses that color for the inactive track, which then looks exactly like the active one
 * (a control at 0 looked fully turned up). Here the inactive track is a light tone of the primary color.
 */
@Composable
fun nlgSliderColors(): SliderColors {
    val cs = MaterialTheme.colorScheme
    return SliderDefaults.colors(
        inactiveTrackColor = cs.primary.copy(alpha = 0.22f),
        inactiveTickColor = cs.primary.copy(alpha = 0.6f),
        activeTickColor = cs.onPrimary.copy(alpha = 0.8f),
    )
}
