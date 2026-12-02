package app.nlg.feature.gallery

import androidx.compose.foundation.layout.heightIn
import app.nlg.core.design.ViewfinderTheme
import app.nlg.core.design.asHeading
import app.nlg.core.design.NlgUndoBar
import kotlinx.coroutines.delay
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.DisposableEffect
import android.util.LruCache
import android.content.Context
import app.nlg.core.design.NlgSpacing
import app.nlg.core.design.NlgShapes
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items as rowItems
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.platform.testTag
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.nlg.core.design.SceneLight
import app.nlg.core.design.outputLabel
import app.nlg.core.media.DevelopService
import app.nlg.core.media.PhotoExport
import app.nlg.core.media.RollService
import app.nlg.core.media.DevelopState
import app.nlg.core.media.Recipe
import app.nlg.core.media.Roll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.RadioButton
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource
import app.nlg.core.settings.AppSettings
import app.nlg.core.settings.GalleryGroup
import app.nlg.core.settings.GallerySort
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.WeekFields
import app.nlg.core.design.R as DesignR
import app.nlg.core.design.NlgPage
import app.nlg.core.design.LocalProMode

/**
 * One capture of the app: DNG, recipe, developed JPEG (if already there) and capture time. Reads the file date, so
 * do not create it on the UI thread. [jpegGone]: the recipe's JPEG is missing in the MediaStore (deleted outside, e.g. in
 * Google Photos); the photo then counts as undeveloped.
 */
data class Shot(val dng: File, val recipe: Recipe?,
                val captured: OffsetDateTime = capturedTime(recipe?.capturedAt, dng),
                val jpegGone: Boolean = false) {
    val jpeg: Uri? get() = if (jpegGone) null else (recipe?.developed?.get("jpeg") as? String)?.let(Uri::parse)
}

/** IDs of the images in the MediaStore that the app sees (its own); null if the query fails. Not on the UI thread. */
private fun mediaImageIds(context: Context): Set<Long>? = runCatching {
    context.contentResolver.query(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
        arrayOf(android.provider.MediaStore.Images.Media._ID), null, null, null)?.use { c ->
        HashSet<Long>(c.count).apply { while (c.moveToNext()) add(c.getLong(0)) }
    }
}.getOrNull()

/** true if the JPEG from [recipe] is surely no longer in the MediaStore; when in doubt false. */
private fun jpegGone(recipe: Recipe?, ids: Set<Long>?): Boolean {
    val uri = (recipe?.developed?.get("jpeg") as? String)?.let(Uri::parse) ?: return false
    val id = runCatching { android.content.ContentUris.parseId(uri) }.getOrNull()?.takeIf { it >= 0 } ?: return false
    return ids != null && id !in ids
}

/**
 * Gallery (docs/12 M5): captures of the app, sorted by capture date or name and optionally grouped by day, week or
 * month (title bar menu, persists across restarts). Tapping opens the view with recipe,
 * development space and delete. [secureSince]: null shows all photos, otherwise only those from this point on (milliseconds;
 * camera from the lock screen, without contact sheet and rolls).
 *
 * [openShot]/[onOpenShot]: name of the DNG that is open in the photo view, held by the caller. This way "Zurück" (back)
 * from the development space opens the same photo view again, although the gallery is not shown in between. Without
 * [onOpenShot] the gallery holds the state itself (across configuration changes).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GalleryScreen(onBack: () -> Unit, onDarkroom: (File) -> Unit, pro: Boolean = LocalProMode.current,
                  secureSince: Long? = null, openShot: String? = null, onOpenShot: ((String?) -> Unit)? = null) {
    val context = LocalContext.current
    val service = remember { DevelopService.get(context) }
    val export = remember { PhotoExport.get(context) }
    val rollService = remember { RollService.get(context) }
    val scope = rememberCoroutineScope()
    var reload by remember { mutableIntStateOf(0) }
    val developing by service.state.collectAsState()
    val lab by rollService.lab.collectAsState()
    // Re-read the photos only when a development ends (Saved, Failed), not on every Developing step: "develop all"
    // would otherwise rescan the whole folder twice per photo
    var lastDone by remember { mutableStateOf(developing.takeIf(::isDone)) }
    LaunchedEffect(developing) { if (isDone(developing) && developing != lastDone) lastDone = developing }
    val rolls by produceState(emptyList<Roll>(), reload, lastDone, lab) {
        value = withContext(Dispatchers.IO) { rollService.rolls.all() }
    }
    // Images of a roll appear only after developing (docs/23 §3)
    val loaded by produceState<List<Shot>?>(null, reload, lastDone, rolls) {
        val hidden = rolls.filter { it.state != Roll.State.DEVELOPED }.flatMap { it.shots }.toSet()
        value = withContext(Dispatchers.IO) {
            // One query for all photos: JPEGs deleted outside count as undeveloped (button, "Alle entwickeln" (develop all))
            val ids = mediaImageIds(context)
            service.store.shots().filter { it.name !in hidden }
                // Camera from the lock screen: only captures from secureSince on, by the time in the file name (old DNGs change later)
                .filter { inSecureSession(app.nlg.core.media.shotMillis(it), secureSince) }
                .map {
                    val recipe = runCatching { service.store.readRecipe(it) }.getOrNull()  // broken recipe: no crash
                    Shot(it, recipe, jpegGone = jpegGone(recipe, ids))
                }
        }
    }
    val settings by service.settings.settings.collectAsState()
    val sort = settings.gallerySort
    val ascending = settings.galleryAscending
    val group = settings.galleryGroup
    // Only hidden and undoable for 5 s; if the app dies before, the photos are kept.
    var pendingDelete by remember { mutableStateOf(emptyList<File>()) }
    // Photos requested together via "Alle entwickeln" (develop all); only for these does the bar show progress.
    var developRequested by remember { mutableStateOf(emptySet<File>()) }
    // Already deleted for good; stay hidden until the list is re-read.
    var deleted by remember { mutableStateOf(emptySet<File>()) }
    val sections = remember(loaded, sort, ascending, group, pendingDelete, deleted) {
        arrange(loaded.orEmpty().filter { it.dng !in pendingDelete && it.dng !in deleted }.map { GalleryItem(it, it.dng.name, it.captured) }, sort, ascending, group)
    }
    val shots = remember(sections) { sections.flatMap { it.items } }  // order of the grid, also when paging
    var ownOpen by rememberSaveable { mutableStateOf<String?>(null) }
    val openName = if (onOpenShot != null) openShot else ownOpen
    val setOpen: (String?) -> Unit = onOpenShot ?: { ownOpen = it }
    // Scroll state before the early return of the photo view, otherwise it is lost on returning
    val grid = rememberLazyGridState()
    // Sort order for which the grid last jumped to the top
    var arrangedFor by remember { mutableStateOf(Triple(sort, ascending, group)) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var message by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }  // delete selected photos?
    fun commitDelete() {
        val batch = pendingDelete
        if (batch.isEmpty()) return
        deleted = deleted + batch
        pendingDelete = emptyList()
        val job = service.deleteShots(batch)
        scope.launch { job.join(); reload++ }
    }
    fun deleteWithUndo(dngs: List<File>) {
        commitDelete()
        pendingDelete = dngs
    }
    LaunchedEffect(pendingDelete) {
        if (pendingDelete.isNotEmpty()) {
            delay(DELETE_UNDO_MS)
            commitDelete()
        }
    }
    val latestPending by rememberUpdatedState(pendingDelete)
    // Delete for good immediately on leaving the gallery.
    DisposableEffect(Unit) { onDispose { service.deleteShots(latestPending) } }
    if (openName != null) {  // photo view with swiping between all photos (docs/28 §3.3)
        androidx.activity.compose.BackHandler { setOpen(null) }
        if (loaded == null) return  // photos are still being read (e.g. after returning from the development space)
        val index = shots.indexOfFirst { it.dng.name == openName }
        if (index < 0) {  // the photo no longer exists: show the grid
            LaunchedEffect(openName) { setOpen(null) }
            return
        }
        // Dark theme around the viewer: sheets and dialogs over the black photo stay dark and do not dazzle
        ViewfinderTheme { PhotoViewer(shots, index, service, export,
            onClose = { setOpen(null) },
            // Remember the photo currently shown (after swiping a different one than the opened one), then switch
            onDarkroom = { dng -> setOpen(dng.name); onDarkroom(dng) },
            onDelete = { dng -> setOpen(null); deleteWithUndo(listOf(dng)) }, onFirstExposure = onBack, pro = pro,
            secure = secureSince != null) }
        return
    }
    if (confirmDelete) {
        val n = selected.size
        AlertDialog(onDismissRequest = { confirmDelete = false },
            title = { Text(pluralStringResource(R.plurals.gallery_delete_selected_title, n, n)) },
            text = { Text(stringResource(R.string.gallery_delete_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    val dngs = shots.filter { it.dng.name in selected }.map { it.dng }
                    selected = emptySet()
                    deleteWithUndo(dngs)
                }, modifier = Modifier.testTag("gallery_delete_confirm")) { Text(stringResource(R.string.gallery_delete)) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(DesignR.string.common_cancel)) } })
    }
    // Selection (delete, contact sheet docs/24 §3): Back ends the selection
    val title = if (selected.isEmpty()) stringResource(R.string.gallery_title)
        else stringResource(R.string.gallery_selected, selected.size)
    NlgPage(title, onBack = { if (selected.isEmpty()) onBack() else selected = emptySet() }, actions = {
            if (selected.isEmpty() && shots.isNotEmpty()) ArrangeMenu(sort, ascending, group) { change ->
                service.settings.updateAsync(change)
            }
            if (selected.isNotEmpty()) {
                TextButton(onClick = { confirmDelete = true }, modifier = Modifier.testTag("gallery_delete_selected")) {
                    Text(stringResource(R.string.gallery_delete), maxLines = 1)
                }
                // Contact sheet only in Pro, only from developed photos (docs/34 §5)
                if (pro && secureSince == null) TextButton(enabled = shots.any { it.dng.name in selected && it.jpeg != null }, onClick = {
                    val dngs = shots.filter { it.dng.name in selected && it.jpeg != null }.map { it.dng }
                    selected = emptySet()
                    message = context.getString(R.string.gallery_sheet_making)
                    scope.launch {
                        message = runCatching { export.contactSheetOf(dngs) }.fold(
                            { uri -> uri?.let { view(context, it, "image/jpeg") }; context.getString(R.string.gallery_sheet_saved) },
                            { it.message })
                    }
                }) { Text(stringResource(R.string.gallery_contact_sheet), maxLines = 1) }
            }
        }) { inner ->
    Box(Modifier.fillMaxSize().padding(inner)) {
    Column(Modifier.fillMaxSize().padding(horizontal = NlgSpacing.M), verticalArrangement = Arrangement.spacedBy(NlgSpacing.S)) {
        // During bulk development the bar shows the progress, the file name would only be noise
        (developing as? DevelopState.Developing)?.takeIf { shots.none { s -> s.jpeg == null && s.dng in developRequested } }?.let {
            Text(stringResource(R.string.gallery_developing, it.dng.nameWithoutExtension), style = MaterialTheme.typography.bodySmall)
        }
        message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (pro && secureSince == null && rolls.isNotEmpty()) RollRow(rolls, lab, service) { r ->
            r.contactSheet?.let { view(context, Uri.parse(it), "image/jpeg") }
        }
        if (loaded == null) {  // still loading: do not report "no photos" (docs/28 Ü6)
            Box(Modifier.fillMaxWidth().padding(top = 48.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.testTag("gallery_loading"))
            }
            return@Column
        }
        if (shots.isEmpty()) {  // empty state invites to take photos (docs/34 §7)
            Column(Modifier.fillMaxWidth().padding(top = 48.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(NlgSpacing.L)) {
                Text(stringResource(R.string.gallery_empty))
                Button(onClick = onBack, modifier = Modifier.testTag("gallery_to_viewfinder")) {
                    Text(stringResource(R.string.gallery_to_viewfinder))
                }
            }
            return@Column
        }
        val undeveloped = shots.filter { it.jpeg == null && it.recipe != null }.map { it.dng }
        val developingCount = undeveloped.count { it in developRequested }
        // If nothing is running anymore although requested photos are missing, the development has failed: after a
        // grace period discard the request so that the button comes back for a new attempt.
        LaunchedEffect(developing, developingCount) {
            if (developingCount > 0 && developing !is DevelopState.Developing) {
                delay(DEVELOP_RETRY_MS)
                developRequested = emptySet()
            }
        }
        if (undeveloped.isNotEmpty() && selected.isEmpty()) DevelopAllBar(undeveloped.size, developingCount) {
            developRequested = undeveloped.toSet()
            undeveloped.forEach(service::developInBackground)
        }
        // New sort order or grouping: start at the top (otherwise the head of the first group would stay out of sight);
        // not when returning from the photo view, where the scroll position stays
        LaunchedEffect(sort, ascending, group) {
            val now = Triple(sort, ascending, group)
            if (now != arrangedFor) {
                arrangedFor = now
                grid.scrollToItem(0)
            }
        }
        LazyVerticalGrid(columns = GridCells.Adaptive(TILE_MIN_WIDTH), state = grid, horizontalArrangement = Arrangement.spacedBy(NlgSpacing.XS),
            verticalArrangement = Arrangement.spacedBy(NlgSpacing.XS)) {
            for (section in sections) {
                val start = section.start
                if (start != null) item(key = "group_$start", span = { GridItemSpan(maxLineSpan) }) {
                    val names = section.items.map { it.dng.name }
                    val all = names.all { it in selected }
                    // Group header: period, count, button for the whole group
                    GroupHeader(sectionLabel(group, start, section.end ?: start), names.size, all) {
                        selected = if (all) selected - names.toSet() else selected + names
                    }
                }
                items(section.items, key = { it.dng.name }) { shot ->
                    val isSelected = shot.dng.name in selected
                    fun toggle() { selected = if (isSelected) selected - shot.dng.name else selected + shot.dng.name }
                    // For TalkBack: look and capture date, with a missing image "Noch nicht entwickelt" (not yet developed)
                    val look = shot.recipe?.let { r -> runCatching { service.library.film(r.film).name }.getOrDefault(r.film) }
                    val date = shot.captured.format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
                        .withLocale(LocalConfiguration.current.locales[0]))
                    val described = listOfNotNull(look, date,
                        if (shot.jpeg == null) stringResource(R.string.gallery_not_developed) else null).joinToString(", ")
                    val selectLabel = stringResource(if (isSelected) R.string.gallery_tile_deselect else R.string.gallery_tile_select)
                    val openLabel = stringResource(R.string.gallery_tile_open)
                    var tileWidth by remember { mutableIntStateOf(0) }
                    Box(Modifier.aspectRatio(0.75f).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .then(if (isSelected) Modifier.border(3.dp, MaterialTheme.colorScheme.primary) else Modifier)
                        .semantics { contentDescription = described; this.selected = isSelected }
                        // Long press selects (delete, in Pro also contact sheet); after that a tap selects more
                        .combinedClickable(onLongClick = { toggle() }, onLongClickLabel = selectLabel,
                            onClickLabel = if (selected.isNotEmpty()) selectLabel else openLabel,
                            onClick = { if (selected.isNotEmpty()) toggle() else setOpen(shot.dng.name) })
                        .onSizeChanged { tileWidth = it.width }
                        .testTag("gallery_shot_${shot.dng.name}")) {
                        // First the cache (key is the URI; newly developed gets a new one), then decode at the tile width
                        // (at least THUMB_MIN_PX, as on phones) once the tile is measured; a smaller cached one is replaced
                        val target = maxOf(THUMB_MIN_PX, tileWidth)
                        val thumb by produceState(shot.jpeg?.let(galleryThumbs::get)?.bitmap, shot.jpeg, target, tileWidth > 0) {
                            val uri = shot.jpeg
                            val cached = uri?.let(galleryThumbs::get)
                            value = when {
                                uri == null -> null
                                cached != null && (cached.target >= target || tileWidth == 0) -> cached.bitmap
                                tileWidth == 0 -> null
                                else -> withContext(Dispatchers.IO) { decodeSampled(context, uri, target) }
                                    ?.also { galleryThumbs.put(uri, Thumb(it, target)) } ?: cached?.bitmap
                            }
                        }
                        thumb?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                            ?: Text(stringResource(R.string.gallery_not_developed), color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall,
                                // is already in the tile's description
                                modifier = Modifier.align(Alignment.Center).padding(NlgSpacing.XS).clearAndSetSemantics {})
                        // Selection not recognizable only by the color of the frame: checkmark at top right
                        if (isSelected) Box(Modifier.align(Alignment.TopEnd).padding(NlgSpacing.S).size(24.dp)
                            .background(MaterialTheme.colorScheme.primary, CircleShape), contentAlignment = Alignment.Center) {
                            Icon(painterResource(DesignR.drawable.ic_symbol_check), null,
                                tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    }
    if (pendingDelete.isNotEmpty()) {
        NlgUndoBar(pluralStringResource(R.plurals.gallery_deleted, pendingDelete.size, pendingDelete.size),
            onUndo = { pendingDelete = emptyList() },
            Modifier.align(Alignment.BottomCenter).padding(NlgSpacing.M))
    }
    }
    }
}

private const val DELETE_UNDO_MS = 5_000L
private const val DEVELOP_RETRY_MS = 3_000L
private const val THUMB_CACHE_BYTES = 48 * 1024 * 1024
private const val THUMB_MIN_PX = 360
/** Three columns on phones down to 360 dp width, more on tablets and unfolded foldables. */
private val TILE_MIN_WIDTH = 104.dp

private fun isDone(s: DevelopState) = s is DevelopState.Saved || s is DevelopState.Failed

/**
 * Bar above the grid for photos with a recipe but without JPEG (not yet developed). It offers
 * bulk development so that one does not have to open every photo individually, and meanwhile shows
 * the progress instead of the button so that one does not request twice.
 */
@Composable
private fun DevelopAllBar(count: Int, developing: Int, onDevelopAll: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(NlgShapes.M).background(cs.surfaceContainerHigh)
        .padding(horizontal = NlgSpacing.L, vertical = NlgSpacing.XS).testTag("gallery_develop_bar"),
        verticalAlignment = Alignment.CenterVertically) {
        val text = if (developing > 0) pluralStringResource(R.plurals.gallery_developing_count, developing, developing)
            else pluralStringResource(R.plurals.gallery_undeveloped_count, count, count)
        Text(text, color = cs.onSurface, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        if (developing > 0) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        else TextButton(onClick = onDevelopAll, modifier = Modifier.testTag("gallery_develop_all")) {
            OneLine(stringResource(R.string.gallery_develop_all))
        }
    }
}

/** Header row of a group: period, number of photos and button to select or deselect the whole group. */
@Composable
private fun GroupHeader(label: String, count: Int, allSelected: Boolean, onToggleAll: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = NlgSpacing.S), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.asHeading())
            Text(pluralStringResource(R.plurals.gallery_group_count, count, count), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(onClick = onToggleAll, modifier = Modifier.testTag("gallery_group_select")) {
            OneLine(stringResource(if (allSelected) R.string.gallery_group_deselect else R.string.gallery_group_select))
        }
    }
}

/** Label of the period: day with weekday, ISO calendar week with first and last day, month with year. */
@Composable
private fun sectionLabel(group: GalleryGroup, start: LocalDate, end: LocalDate): String {
    val locale = LocalConfiguration.current.locales[0]
    return when (group) {
        GalleryGroup.MONTH -> start.format(DateTimeFormatter.ofPattern("LLLL yyyy", locale))
        GalleryGroup.WEEK -> {
            val f = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
            stringResource(R.string.gallery_group_week, start.get(WeekFields.ISO.weekOfWeekBasedYear()), start.format(f), end.format(f))
        }
        else -> start.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale))
    }
}

/** Title bar menu: sorting, direction and grouping. */
@Composable
private fun ArrangeMenu(sort: GallerySort, ascending: Boolean, group: GalleryGroup,
                        onChange: ((AppSettings) -> AppSettings) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val label = stringResource(R.string.gallery_arrange)
    Box {
        val color = MaterialTheme.colorScheme.onSurface
        Box(Modifier.size(48.dp).clip(CircleShape).clickable { open = true }.testTag("gallery_arrange")
            .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(24.dp)) { drawArrange(color) }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            @Composable
            fun choice(text: Int, chosen: Boolean, tag: String, change: (AppSettings) -> AppSettings) =
                DropdownMenuItem(text = { Text(stringResource(text)) }, modifier = Modifier.testTag(tag),
                    leadingIcon = { RadioButton(selected = chosen, onClick = null) },
                    onClick = { onChange(change) })
            MenuHeading(R.string.gallery_sort_by)
            choice(R.string.gallery_sort_captured, sort == GallerySort.CAPTURED, "gallery_sort_captured") {
                it.copy(gallerySort = GallerySort.CAPTURED)
            }
            choice(R.string.gallery_sort_name, sort == GallerySort.NAME, "gallery_sort_name") { it.copy(gallerySort = GallerySort.NAME) }
            HorizontalDivider()
            choice(R.string.gallery_sort_descending, !ascending, "gallery_sort_descending") { it.copy(galleryAscending = false) }
            choice(R.string.gallery_sort_ascending, ascending, "gallery_sort_ascending") { it.copy(galleryAscending = true) }
            HorizontalDivider()
            MenuHeading(R.string.gallery_group_by)
            for ((g, text) in listOf(GalleryGroup.NONE to R.string.gallery_group_none, GalleryGroup.DAY to R.string.gallery_group_day,
                    GalleryGroup.WEEK to R.string.gallery_group_week_choice, GalleryGroup.MONTH to R.string.gallery_group_month)) {
                choice(text, group == g, "gallery_group_${g.name.lowercase()}") { it.copy(galleryGroup = g) }
            }
        }
    }
}

@Composable
private fun MenuHeading(text: Int) = Text(stringResource(text), style = MaterialTheme.typography.labelMedium,
    color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = NlgSpacing.L, vertical = NlgSpacing.S))

/** Sort icon: three lines, shorter toward the bottom. */
private fun DrawScope.drawArrange(c: Color) {
    val w = size.width
    val stroke = w * 0.09f
    for ((i, len) in listOf(0.8f, 0.55f, 0.3f).withIndex()) {
        val y = w * (0.28f + 0.22f * i)
        drawLine(c, Offset(w * 0.1f, y), Offset(w * (0.1f + len), y), stroke, StrokeCap.Round)
    }
}

/** Rolls (docs/23): loaded, in the lab (with progress) or developed; tapping opens the contact sheet. */
@Composable
private fun RollRow(rolls: List<Roll>, lab: Map<String, Pair<Int, Int>>, service: DevelopService, onOpen: (Roll) -> Unit) {
    Text(stringResource(R.string.gallery_rolls), style = MaterialTheme.typography.titleSmall, modifier = Modifier.asHeading())
    LazyRow(horizontalArrangement = Arrangement.spacedBy(NlgSpacing.S)) {
        rowItems(rolls, key = { it.id }) { r ->
            val film = runCatching { service.library.film(r.film).name }.getOrDefault(r.film)
            val state = when (r.state) {
                Roll.State.LOADED -> stringResource(R.string.gallery_roll_loaded, r.exposed, r.length)
                Roll.State.IN_LAB -> lab[r.id]?.let { (d, n) -> stringResource(R.string.gallery_roll_lab_progress, d, n) }
                    ?: stringResource(R.string.gallery_roll_lab)
                Roll.State.DEVELOPED -> stringResource(R.string.gallery_roll_developed, r.exposed)
            }
            Column(Modifier.width(140.dp).background(MaterialTheme.colorScheme.surfaceVariant, NlgShapes.M)
                .clickable(enabled = r.contactSheet != null) { onOpen(r) }.padding(NlgSpacing.M)) {
                Text(film, style = MaterialTheme.typography.titleSmall)
                Text(state, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(r.id.removePrefix("ROLL_").take(8).let { "${it.substring(6, 8)}.${it.substring(4, 6)}.${it.substring(0, 4)}" },
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** View a file in another app (contact sheet). */
private fun view(context: Context, uri: Uri, mime: String) {
    runCatching {
        context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(uri, mime)
            .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

// Thumbnails of the grid so that the photo view shows something immediately.
internal class Thumb(val bitmap: Bitmap, val target: Int)

internal val galleryThumbs = object : LruCache<Uri, Thumb>(THUMB_CACHE_BYTES) {
    override fun sizeOf(key: Uri, value: Thumb) = value.bitmap.allocationByteCount
}

/** Photo from the MediaStore, downscaled to a long side of about [target] pixels (JPEG, WebP; JPEG XL if Android can). */
internal fun decodeSampled(context: Context, uri: Uri, target: Int): Bitmap? = runCatching {
    android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(context.contentResolver, uri)) { d, i, _ ->
        // as float: integer-decoded e.g. 700 px at target 360 full
        val s = maxOf(1f, maxOf(i.size.width, i.size.height) / target.toFloat())
        d.setTargetSize((i.size.width / s).toInt().coerceAtLeast(1), (i.size.height / s).toInt().coerceAtLeast(1))
    }
}.getOrNull() ?: runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= target) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
}.getOrNull()

/** Button text on one line: better the whole button on the next line than a break in the middle of a word. */
@Composable
private fun OneLine(text: String) = Text(text, maxLines = 1, softWrap = false)
