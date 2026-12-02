package app.nlg.core.design

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.unit.dp

/**
 * Shapes of the app (docs/34 §7). The radii are in [nlgShapes] and thus in `MaterialTheme.shapes`; Material components
 * and own surfaces use the same values this way. Mapping of old radii: 6, 8, 10 dp → [S]; 12, 14 dp → [M];
 * 16, 18 dp → [L]; pills and circles (radius ≥ half the height, e.g. 20–28 dp on low elements) → [Full].
 */
object NlgShapes {
    /** 8 dp: small surfaces such as chips, markers, thumbnails. */
    val S: CornerBasedShape @Composable @ReadOnlyComposable get() = MaterialTheme.shapes.small
    /** 12 dp: cards and tiles. */
    val M: CornerBasedShape @Composable @ReadOnlyComposable get() = MaterialTheme.shapes.medium
    /** 16 dp: large cards and surfaces. */
    val L: CornerBasedShape @Composable @ReadOnlyComposable get() = MaterialTheme.shapes.large
    /** Fully rounded: pills, round buttons. */
    val Full: CornerBasedShape = CircleShape
}

/** Radii for `MaterialTheme(shapes = …)`; small, medium and large correspond to [NlgShapes.S], [NlgShapes.M], [NlgShapes.L]. */
val nlgShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

/**
 * Spacing on the 4/8 dp grid (docs/34 §7): page margin [L], within a group [S] to [M], between groups [XL].
 */
object NlgSpacing {
    val XS = 4.dp
    val S = 8.dp
    val M = 12.dp
    val L = 16.dp
    val XL = 24.dp
}
