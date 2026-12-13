package app.nlg.feature.gallery

import android.graphics.Bitmap
import app.nlg.core.design.NlgSpacing
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.nlg.core.media.PhotoExport
import app.nlg.core.media.FilmBorderLayout.Style
import java.io.File
import kotlinx.coroutines.CancellationException

/**
 * Choose a film border (docs/31 §4): preview of the photo, border styles, "Bild bis an den Rand" (image to the edge); sharing creates the copy in
 * full size. The suggestion is the border matching the photo's film type.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BorderSheet(export: PhotoExport, dng: File, onShare: (Style, Boolean) -> Unit, onDismiss: () -> Unit) {
    // The suggestion reads the recipe from disk: off the main thread; the preview waits for it
    var loaded by remember(dng) { mutableStateOf(false) }
    var style by remember(dng) { mutableStateOf(Style.NEGATIVE_35) }
    LaunchedEffect(dng) {
        val info = try { export.loadBorderInfo(dng) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        info?.suggested?.let { style = it }
        loaded = true
    }
    var inImage by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(dng, style, inImage, loaded) {
        if (!loaded) return@LaunchedEffect
        preview = runCatching { export.borderPreview(dng, style, inImage) }.getOrNull()
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = NlgSpacing.L).padding(bottom = NlgSpacing.XL), verticalArrangement = Arrangement.spacedBy(NlgSpacing.M)) {
            Text(stringResource(R.string.gallery_border_title), style = MaterialTheme.typography.titleMedium)
            Box(Modifier.fillMaxWidth().height(300.dp), contentAlignment = Alignment.Center) {
                preview?.let {
                    Image(it.asImageBitmap(), null, Modifier.fillMaxWidth().height(300.dp).testTag("border_preview"),
                        contentScale = ContentScale.Fit)
                } ?: CircularProgressIndicator()
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(NlgSpacing.S)) {
                for (s in Style.entries) {
                    FilterChip(selected = s == style, onClick = { style = s }, enabled = loaded, label = { Text(stringResource(label(s)), maxLines = 1) },
                        modifier = Modifier.testTag("border_${s.name.lowercase()}"))
                }
            }
            // Film exposed over its full width has no border that could fade into the photo; the lantern slide shows
            // the whole photo, its mask and tape are opaque
            if (style != Style.SPROCKET_35 && style != Style.LANTERN_SLIDE) Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.gallery_border_in_image), style = MaterialTheme.typography.bodyLarge)
                    Text(stringResource(R.string.gallery_border_in_image_hint), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = inImage, onCheckedChange = { inImage = it }, modifier = Modifier.testTag("border_in_image"))
            }
            Button(onClick = { onShare(style, inImage) }, modifier = Modifier.fillMaxWidth().testTag("border_share")) {
                Text(stringResource(R.string.gallery_share))
            }
        }
    }
}

private fun label(s: Style): Int = when (s) {
    Style.NEGATIVE_35 -> R.string.border_negative_35
    Style.SLIDE_35 -> R.string.border_slide_35
    Style.BW_35 -> R.string.border_bw_35
    Style.SPROCKET_35 -> R.string.border_sprocket_35
    Style.SLIDE_MOUNT -> R.string.border_slide_mount
    Style.LANTERN_SLIDE -> R.string.border_lantern_slide
    Style.MEDIUM_66 -> R.string.border_medium_66
    Style.MEDIUM_67 -> R.string.border_medium_67
    Style.INSTANT_SQUARE -> R.string.border_instant_square
    Style.INSTANT_MINI -> R.string.border_instant_mini
    Style.INSTANT_WIDE -> R.string.border_instant_wide
    Style.SHEET_45 -> R.string.border_sheet_45
}
