package app.nlg.feature.gallery

import app.nlg.core.media.DevelopState
import androidx.compose.runtime.collectAsState
import androidx.compose.material3.Button
import android.content.Context
import app.nlg.core.design.NlgSpacing
import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.nlg.core.design.SceneLight
import app.nlg.core.design.outputLabel
import app.nlg.core.engine.FilmSettingFields
import app.nlg.core.media.DevelopService
import app.nlg.core.media.PhotoExport
import app.nlg.core.media.Xmp
import app.nlg.core.presets.RecipeV1
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.nlg.core.design.R as DesignR

/**
 * Photo view (docs/28 §3.3): image borderless on black, swiping between photos, zoom with two fingers or
 * double tap. A tap hides and shows the bars. At the bottom share, edit, info, delete and "Mehr" (more) (share with
 * film border, as first exposure, DNG, TIFF). Details about the photo in the info sheet. [secure] (camera from the
 * lock screen) hides share and "Mehr" (more).
 */
@Composable
internal fun PhotoViewer(shots: List<Shot>, start: Int, service: DevelopService, export: PhotoExport, onClose: () -> Unit,
                         onDarkroom: (File) -> Unit, onDelete: (File) -> Unit, onFirstExposure: () -> Unit,
                         pro: Boolean = true, secure: Boolean = false) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState(initialPage = start.coerceIn(0, shots.lastIndex)) { shots.size }
    // Full-size images of the last pages: swiping back does not decode 2400 px again. Never recycled, the pager may
    // still draw an evicted one; the GC frees it.
    val fullImages = remember { android.util.LruCache<android.net.Uri, Bitmap>(FULL_IMAGE_CACHE) }
    var bars by remember { mutableStateOf(true) }
    var zoomed by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    var border by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val shot = shots[pager.currentPage.coerceIn(0, shots.lastIndex)]
    val developed = shot.jpeg != null
    val developState by service.state.collectAsState()
    LaunchedEffect(pager.currentPage) { message = null }

    Box(Modifier.fillMaxSize().background(Color.Black).testTag("photo_viewer")) {
        HorizontalPager(pager, Modifier.fillMaxSize(), userScrollEnabled = !zoomed, key = { shots[it].dng.name }) { page ->
            val pageShot = shots[page]
            ZoomableShot(pageShot, fullImages, active = page == pager.currentPage, onTap = { bars = !bars },
                onZoomed = { if (page == pager.currentPage) zoomed = it },
                developing = (developState as? DevelopState.Developing)?.dng == pageShot.dng,
                onDevelop = if (pageShot.recipe != null) ({ service.developInBackground(pageShot.dng) }) else null)
        }
        if (bars) {
            // Top: back and film
            Row(Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.45f)).windowInsetsPadding(WindowInsets.statusBars)
                .padding(horizontal = NlgSpacing.XS, vertical = NlgSpacing.XS), verticalAlignment = Alignment.CenterVertically) {
                BarIcon(stringResource(DesignR.string.common_back), "photo_back", onClose) { drawBack(it) }
                val title = shot.recipe?.let { r -> runCatching { service.library.film(r.film).name }.getOrDefault(r.film) }.orEmpty()
                Text(title, color = Color.White, style = MaterialTheme.typography.titleLarge, maxLines = 1,
                    modifier = Modifier.weight(1f).padding(start = NlgSpacing.S))
                Text(stringResource(R.string.gallery_counter, pager.currentPage + 1, shots.size), color = Color.White.copy(alpha = 0.7f),
                    style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(end = NlgSpacing.M))
            }
            // Bottom: share, edit, info, delete, more
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.45f))
                .windowInsetsPadding(WindowInsets.navigationBars)) {
                message?.let {
                    Text(it, color = Color.White, style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = NlgSpacing.L, vertical = NlgSpacing.S).testTag("photo_message"))
                }
                Row(Modifier.fillMaxWidth().padding(vertical = NlgSpacing.S), horizontalArrangement = Arrangement.SpaceEvenly) {
                    // Camera from the lock screen: neither share nor "Mehr" (more) (both hand photos to other apps)
                    if (!secure) BarIcon(stringResource(R.string.gallery_share), "photo_share", enabled = developed, onClick = {
                        scope.launch {
                            runCatching { share(context, export.shareCopy(shot.dng, File(context.cacheDir, "share"))) }
                                .onFailure { message = it.message }
                        }
                    }) { drawShare(it) }
                    BarIcon(stringResource(R.string.gallery_open_darkroom), "photo_edit", enabled = shot.recipe != null,
                        onClick = { onDarkroom(shot.dng) }) { drawSliders(it) }
                    BarIcon(stringResource(R.string.gallery_info), "photo_info", onClick = { info = true }) { drawInfo(it) }
                    BarIcon(stringResource(R.string.gallery_delete), "photo_delete", onClick = { confirm = true }) { drawTrash(it) }
                    if (!secure) Box {
                        BarIcon(stringResource(R.string.gallery_more), "photo_more", onClick = { more = true }) { drawMore(it) }
                        DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.gallery_share_edge)) }, enabled = developed,
                                modifier = Modifier.testTag("photo_more_border"), onClick = { more = false; border = true })
                            // First exposure, DNG and TIFF only in Pro (docs/34 §5)
                            if (pro) DropdownMenuItem(text = { Text(stringResource(R.string.gallery_first_exposure)) }, enabled = shot.recipe != null,
                                onClick = {
                                    more = false
                                    scope.launch {
                                        runCatching { service.useAsFirstExposure(shot.dng) }
                                            .onSuccess { onFirstExposure() }.onFailure { message = it.message }
                                    }
                                })
                            if (pro) DropdownMenuItem(text = { Text(stringResource(R.string.gallery_export_dng)) }, onClick = {
                                more = false
                                message = context.getString(R.string.gallery_exporting)
                                scope.launch {
                                    message = runCatching { export.exportDng(shot.dng); context.getString(R.string.gallery_exported_dng) }
                                        .getOrElse { it.message }
                                }
                            })
                            if (pro) DropdownMenuItem(text = { Text(stringResource(R.string.gallery_export_tiff)) }, enabled = shot.recipe != null,
                                onClick = {
                                    more = false
                                    message = context.getString(R.string.gallery_exporting)
                                    scope.launch {
                                        message = runCatching { service.exportTiff(shot.dng); context.getString(R.string.gallery_exported_tiff) }
                                            .getOrElse { it.message }
                                    }
                                })
                        }
                    }
                }
            }
        }
    }
    if (info) InfoSheet(shot, service, pro) { info = false }
    if (border) BorderSheet(export, shot.dng, onDismiss = { border = false }, onShare = { style, inImage ->
        border = false
        scope.launch {
            runCatching { share(context, export.shareWithBorder(shot.dng, File(context.cacheDir, "share"), style, inImage)) }
                .onFailure { message = it.message }
        }
    })
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.gallery_delete_title)) },
            text = { Text(stringResource(R.string.gallery_delete_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    onDelete(shot.dng)
                }, modifier = Modifier.testTag("photo_delete_confirm")) { Text(stringResource(R.string.gallery_delete)) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(DesignR.string.common_cancel)) } },
        )
    }
}

/** A photo with zoom: two fingers or double tap (2.5×); pan only when zoomed, otherwise the pager swipes. */
@Composable
private fun ZoomableShot(shot: Shot, fullImages: android.util.LruCache<android.net.Uri, Bitmap>, active: Boolean,
                         onTap: () -> Unit, onZoomed: (Boolean) -> Unit, developing: Boolean, onDevelop: (() -> Unit)?) {
    val context = LocalContext.current
    // First the preview image, then the full size.
    // Key is the URI: a new development gets a new one
    val image by produceState(shot.jpeg?.let { fullImages.get(it) ?: galleryThumbs.get(it)?.bitmap }, shot.jpeg) {
        val uri = shot.jpeg
        if (uri == null) {
            value = null
            return@produceState
        }
        fullImages.get(uri)?.let { value = it; return@produceState }
        value = galleryThumbs.get(uri)?.bitmap ?: withContext(Dispatchers.IO) { decodeSampled(context, uri, 360) }
        withContext(Dispatchers.IO) { decodeSampled(context, uri, 2400) }?.let { fullImages.put(uri, it); value = it }
    }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    // Deep zoom on the current page: decode this one photo up to SHARP_SIDE, so grain and detail show real pixels
    // instead of the upscaled 2400 px image. Only the active page holds it; it is dropped on page change.
    // It is not recycled, because it may still be drawn.
    var sharp by remember(shot.jpeg) { mutableStateOf<Bitmap?>(null) }
    val wantSharp = active && scale > SHARP_FROM_ZOOM
    LaunchedEffect(wantSharp, shot.jpeg) {
        val uri = shot.jpeg ?: return@LaunchedEffect
        if (wantSharp && sharp == null) sharp = withContext(Dispatchers.IO) { decodeSampled(context, uri, SHARP_SIDE) }
    }
    LaunchedEffect(active) { if (!active) { scale = 1f; offset = Offset.Zero; sharp = null } }
    fun set(s: Float, o: Offset, w: Float, h: Float) {
        scale = s.coerceIn(1f, 5f)
        val mx = w * (scale - 1f) / 2f
        val my = h * (scale - 1f) / 2f
        offset = Offset(o.x.coerceIn(-mx, mx), o.y.coerceIn(-my, my))
        onZoomed(scale > 1.01f)
    }
    Box(Modifier.fillMaxSize()
        .pointerInput(shot.dng) {
            detectTapGestures(onTap = { onTap() }, onDoubleTap = {
                if (scale > 1.01f) set(1f, Offset.Zero, size.width.toFloat(), size.height.toFloat())
                else set(2.5f, Offset.Zero, size.width.toFloat(), size.height.toFloat())
            })
        }
        .pointerInput(shot.dng) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                do {
                    val event = awaitPointerEvent()
                    val fingers = event.changes.count { it.pressed }
                    if (fingers > 1 || scale > 1.01f) {
                        set(scale * event.calculateZoom(), offset + event.calculatePan(), size.width.toFloat(), size.height.toFloat())
                        event.changes.forEach { if (it.positionChanged()) it.consume() }
                    }
                } while (event.changes.any { it.pressed })
            }
        }, contentAlignment = Alignment.Center) {
        val bmp = sharp ?: image
        if (bmp != null) {
            Image(bmp.asImageBitmap(), null, Modifier.fillMaxSize().graphicsLayer {
                scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y
            }, contentScale = ContentScale.Fit)
        } else if (shot.jpeg != null || developing) {
            CircularProgressIndicator(color = Color.White)
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(NlgSpacing.L)) {
                Text(stringResource(R.string.gallery_not_developed), color = Color.White)
                if (onDevelop != null) Button(onClick = onDevelop, modifier = Modifier.testTag("photo_develop")) {
                    Text(stringResource(R.string.gallery_develop_now), maxLines = 1)
                }
            }
        }
    }
}

/** Details about the photo (docs/28 §3.3): film and output, light, process, status, capture, size; expandable all values, copy recipe as JSON. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InfoSheet(shot: Shot, service: DevelopService, pro: Boolean, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = NlgSpacing.XL).padding(bottom = NlgSpacing.XL)
            .testTag("photo_info_sheet"),
            verticalArrangement = Arrangement.spacedBy(NlgSpacing.S)) {
            val r = shot.recipe
            if (r == null) {
                Text(stringResource(R.string.gallery_not_developed))
                return@Column
            }
            val film = runCatching { service.library.film(r.film).name }.getOrDefault(r.film)
            val outName = service.library.outputs.firstOrNull { it.id == r.output }?.name
            // Simple (docs/34 §5): film and preset, strength, capture, size; Pro additionally output, light, cross, estimate, values
            val preset = r.userPreset?.let { service.library.userPresets.get(it)?.name }
            if (pro) Text(stringResource(R.string.gallery_recipe_film, film, outputLabel(r.output, outName)), style = MaterialTheme.typography.titleMedium)
            else Text(listOfNotNull(film, preset).joinToString(" · "), style = MaterialTheme.typography.titleMedium)
            if (pro && preset != null) Text(preset)
            val strength = r.settings["core.strength"]
            if (strength != null && kotlin.math.abs(strength - 1f) >= 0.005f) Text(stringResource(R.string.gallery_strength, kotlin.math.round(strength * 100f).toInt()))
            val measured = (r.developed["cctK"] as? Number)?.toDouble()
            val light = SceneLight.of(r.cctK)
            if (pro) Text(if (light == SceneLight.AUTO && measured != null) stringResource(R.string.gallery_light_measured, measured)
                 else stringResource(light.label))
            if (pro && r.cross) Text(stringResource(DesignR.string.process_cross))
            if (pro && r.developed["status"] as? String == "estimate")
                Text(stringResource(R.string.gallery_status_estimate), color = MaterialTheme.colorScheme.tertiary)
            if (r.capturedAt.isNotBlank()) Text(stringResource(R.string.gallery_captured, r.capturedAt.take(19).replace('T', ' ')),
                style = MaterialTheme.typography.bodyMedium)
            exposureLabel(r.camera)?.let { (iso, shutter) ->
                Text(stringResource(R.string.gallery_exposure_info, iso, shutter), style = MaterialTheme.typography.bodyMedium)
            }
            (r.developed["width"] as? Number)?.let { w ->
                Text(stringResource(R.string.gallery_size, w.toInt(), (r.developed["height"] as Number).toInt()),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (pro) RecipeValues(r)
        }
    }
}

/** All values of the recipe as in the JPEG (XMP nlg:Setting.*, blocks) and the recipe as JSON to the clipboard. */
@Composable
private fun RecipeValues(r: app.nlg.core.media.Recipe) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    Row(horizontalArrangement = Arrangement.spacedBy(NlgSpacing.S)) {
        TextButton(onClick = { open = !open }, modifier = Modifier.testTag("photo_info_values_toggle")) {
            Text(stringResource(if (open) R.string.gallery_values_hide else R.string.gallery_values_show))
        }
        TextButton(onClick = {
            val json = org.json.JSONObject(Xmp.shareableRecipe(r)).toString(2)
            val cm = context.getSystemService(android.content.ClipboardManager::class.java)
            cm.setPrimaryClip(android.content.ClipData.newPlainText("nlg recipe", json))
        }, modifier = Modifier.testTag("photo_info_copy_json")) { Text(stringResource(R.string.gallery_copy_json)) }
    }
    if (!open) return
    val mono = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
    Column(Modifier.testTag("photo_info_values"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        // The recipe stores only deviations from the preset
        if (r.settings.isEmpty() && r.unknown.settings.isEmpty() && r.adjustments.modules.isEmpty())
            Text(stringResource(R.string.gallery_values_unchanged), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        // Technical keys and numbers as in the JPEG, no translation texts
        val lines = buildList {
            if (r.adjustments.modules.isNotEmpty()) add("modules  " + r.adjustments.modules.joinToString(", "))
            addAll(settingsInfoLines(r.settings, r.unknown.settings))
        }
        lines.forEach { Text(it, style = mono) }
    }
}

/** Icon in the bar: 48 dp area, drawn icon, label for TalkBack. */
@Composable
private fun BarIcon(label: String, tag: String, onClick: () -> Unit, enabled: Boolean = true, icon: DrawScope.(Color) -> Unit) {
    val color = if (enabled) Color.White else Color.White.copy(alpha = 0.35f)
    Box(Modifier.size(48.dp).clip(CircleShape).clickable(enabled = enabled, onClick = onClick).testTag(tag)
        .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(24.dp)) { icon(color) }
    }
}

private fun share(context: Context, file: File) {
    val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".files", file)
    val mime = when (file.extension) { "jxl" -> "image/jxl"; "webp" -> "image/webp"; else -> "image/jpeg" }
    val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType(mime)
        .putExtra(android.content.Intent.EXTRA_STREAM, uri)
        .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
    // Without ClipData createChooser does not pass FLAG_GRANT_READ_URI_PERMISSION on to the chooser;
    // it then cannot read the URI and shows no preview image (permission denial in the log).
    send.clipData = android.content.ClipData.newRawUri(null, uri)
    context.startActivity(android.content.Intent.createChooser(send, null).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
}

// --- Icons (drawn like in the viewfinder, no icon pack) ------------------------------------------------------

private fun DrawScope.drawBack(c: Color) {
    val s = size.minDimension
    val w = s * 0.09f
    drawLine(c, Offset(s * 0.2f, s / 2), Offset(s * 0.82f, s / 2), w, StrokeCap.Round)
    drawLine(c, Offset(s * 0.2f, s / 2), Offset(s * 0.46f, s * 0.24f), w, StrokeCap.Round)
    drawLine(c, Offset(s * 0.2f, s / 2), Offset(s * 0.46f, s * 0.76f), w, StrokeCap.Round)
}

private fun DrawScope.drawShare(c: Color) {
    val s = size.minDimension
    val w = s * 0.08f
    val a = Offset(s * 0.74f, s * 0.2f)
    val b = Offset(s * 0.26f, s * 0.5f)
    val d = Offset(s * 0.74f, s * 0.8f)
    drawLine(c, a, b, w)
    drawLine(c, b, d, w)
    for (p in listOf(a, b, d)) drawCircle(c, s * 0.12f, p)
}

private fun DrawScope.drawSliders(c: Color) {
    val s = size.minDimension
    val w = s * 0.08f
    for ((i, k) in listOf(0.3f, 0.65f, 0.45f).withIndex()) {
        val y = s * (0.22f + i * 0.28f)
        drawLine(c, Offset(s * 0.1f, y), Offset(s * 0.9f, y), w, StrokeCap.Round)
        drawCircle(c, s * 0.1f, Offset(s * k, y))
    }
}

private fun DrawScope.drawInfo(c: Color) {
    val s = size.minDimension
    val w = s * 0.08f
    drawCircle(c, s * 0.42f, Offset(s / 2, s / 2), style = Stroke(w))
    drawLine(c, Offset(s / 2, s * 0.46f), Offset(s / 2, s * 0.72f), w, StrokeCap.Round)
    drawCircle(c, w * 0.8f, Offset(s / 2, s * 0.3f))
}

private fun DrawScope.drawTrash(c: Color) {
    val s = size.minDimension
    val w = s * 0.08f
    drawLine(c, Offset(s * 0.14f, s * 0.24f), Offset(s * 0.86f, s * 0.24f), w, StrokeCap.Round)
    drawLine(c, Offset(s * 0.4f, s * 0.12f), Offset(s * 0.6f, s * 0.12f), w, StrokeCap.Round)
    drawRoundRect(c, Offset(s * 0.24f, s * 0.24f), Size(s * 0.52f, s * 0.64f), CornerRadius(s * 0.06f), style = Stroke(w))
    drawLine(c, Offset(s * 0.42f, s * 0.4f), Offset(s * 0.42f, s * 0.74f), w * 0.8f, StrokeCap.Round)
    drawLine(c, Offset(s * 0.58f, s * 0.4f), Offset(s * 0.58f, s * 0.74f), w * 0.8f, StrokeCap.Round)
}

private fun DrawScope.drawMore(c: Color) {
    val s = size.minDimension
    for (k in 0 until 3) drawCircle(c, s * 0.09f, Offset(s / 2, s * (0.22f + k * 0.28f)))
}

/** ISO and shutter speed from the recipe's camera data; null if one of the values is missing, so that no half line appears. */
internal fun exposureLabel(camera: Map<String, Any?>): Pair<Int, String>? {
    val iso = (camera["iso"] as? Number)?.toInt()?.takeIf { it > 0 } ?: return null
    val ns = (camera["exposureNs"] as? Number)?.toLong()?.takeIf { it > 0 } ?: return null
    return iso to shutterLabel(ns)
}

/** Shutter speed readable: from 0.3 s as seconds with a decimal separator, below as a fraction (1/125 s), as known from cameras. */
internal fun shutterLabel(ns: Long): String {
    val seconds = ns / 1e9
    if (seconds >= 0.3) return String.format(java.util.Locale.getDefault(), "%.1f s", seconds)
    return "1/${kotlin.math.round(1.0 / seconds).toLong()} s"
}

/**
 * Rows of the controls in the info view, looking like before format 3 (UI unchanged, Spec §5.9): keys as
 * formerly in the recipe (ev, filtrationCc ..., all block controls as "lens"), alphabetical, values with %.4g. The names come
 * from the frozen migration table (RecipeV1); a key appears as soon as one of its controls is in the recipe,
 * missing values show the default; lens extends to the last existing block control. Controls without a former name (new modules) appear under their qualified name.
 * [unknown]: values that this app does not know (Recipe.unknown.settings: old keys from RecipeV1.toV3, names of a
 * newer app); they appear as before Plan 4a under their name in the list, numbers and number lists with %.4g, anything
 * else as JSON text.
 */
internal fun settingsInfoLines(settings: Map<String, Float>, unknown: Map<String, Any?> = emptyMap()): List<String> {
    fun value(name: String): Float =
        settings[name] ?: FilmSettingFields.indexOf(name).takeIf { it >= 0 }?.let { FilmSettingFields.DEFAULTS[it] } ?: 0f
    fun fmt(values: List<Float>) = values.joinToString(", ") { String.format(Locale.ROOT, "%.4g", it) }
    val old = sortedMapOf<String, List<Float>>()
    for ((key, n) in RecipeV1.BASE_KEYS) {
        val names = if (n == 1) listOf(RecipeV1.SETTING_NAMES.getValue(key))
        else List(n) { RecipeV1.SETTING_NAMES.getValue("$key[$it]") }
        if (names.any { it in settings }) old[key] = names.map(::value)
    }
    // lens as before only as long as in the recipe: up to the last existing block control (old, short recipes)
    val lens = RecipeV1.LENS_ORDER.map { RecipeV1.SETTING_NAMES.getValue(it) }
    val n = lens.indexOfLast { it in settings } + 1
    if (n > 0) old["lens"] = lens.take(n).map(::value)
    val known = RecipeV1.SETTING_NAMES.values.toSet()
    settings.filterKeys { it !in known }.forEach { (k, v) -> old[k] = listOf(v) }
    val lines = sortedMapOf<String, String>()
    old.forEach { (k, v) -> lines[k] = fmt(v) }
    unknown.forEach { (k, v) -> lines.putIfAbsent(k, unknownInfoValue(v)) }
    return lines.map { (k, v) -> "$k  $v" }
}

/** Value of an unknown control: number or number list with %.4g, anything else as JSON text. */
private fun unknownInfoValue(v: Any?): String = when {
    v is Number -> String.format(Locale.ROOT, "%.4g", v.toDouble())
    v is List<*> && v.isNotEmpty() && v.all { it is Number } ->
        v.joinToString(", ") { String.format(Locale.ROOT, "%.4g", (it as Number).toDouble()) }
    v == null -> "null"
    v is String -> org.json.JSONObject.quote(v)
    v is Map<*, *> -> org.json.JSONObject(v).toString()
    v is List<*> -> org.json.JSONArray(v).toString()
    else -> v.toString()
}

/** Full-size images kept by the photo view (current page and its neighbours). */
private const val FULL_IMAGE_CACHE = 3
// Zoom above which the active page gets the sharp image (2400 px fill a phone screen up to about 1.7×)
private const val SHARP_FROM_ZOOM = 1.7f
// Long side of the sharp image: 4800 × 3600 × 4 B ≈ 69 MB stays below the 100 MB a canvas draws (12 MP photos at full size)
private const val SHARP_SIDE = 4800
