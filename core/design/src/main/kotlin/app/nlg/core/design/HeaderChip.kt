package app.nlg.core.design

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp

/** Highest font scale of a header chip: larger and the header no longer fits over the image. */
const val HEADER_CHIP_MAX_FONT_SCALE = 1.5f

/** Visible minimum height of a header chip; the touch target is at least 48 dp tall. */
val HEADER_CHIP_HEIGHT = 32.dp

/**
 * Chip of the header above the viewfinder image (docs/34 §7): one design for format, lock, HDR, long, bokeh,
 * double exposure, roll and "Pro-Werte aktiv" (pro values active). [active] (selected or switched on by hand) is
 * `primary` with `onPrimary`, otherwise a semi-transparent background of `scrim` with a border so that the text stays legible even over
 * a bright subject. Medium font, single line, at most [HEADER_CHIP_MAX_FONT_SCALE] times; touch target at least 48 dp.
 */
@Composable
fun HeaderChip(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, active: Boolean = false,
               onClickLabel: String? = null) {
    val cs = MaterialTheme.colorScheme
    val shape = NlgShapes.S
    Box(modifier.minimumInteractiveComponentSize()
        .clickable(onClickLabel = onClickLabel, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center) {
        Box(Modifier.heightIn(min = HEADER_CHIP_HEIGHT).clip(shape)
            .then(if (active) Modifier.background(cs.primary, shape)
                else Modifier.background(cs.scrim.copy(alpha = 0.45f), shape).border(1.dp, cs.outline, shape))
            .padding(horizontal = 10.dp, vertical = 4.dp), contentAlignment = Alignment.Center) {
            CappedFontScale(HEADER_CHIP_MAX_FONT_SCALE) {
                Text(text, color = if (active) cs.onPrimary else cs.onSurface, style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false)
            }
        }
    }
}

/** Limit the font scale for [content] to at most [max] (spacing in dp stays unchanged). */
@Composable
fun CappedFontScale(max: Float, content: @Composable () -> Unit) {
    val d = LocalDensity.current
    if (d.fontScale <= max) content()
    else CompositionLocalProvider(LocalDensity provides Density(d.density, max), content = content)
}
