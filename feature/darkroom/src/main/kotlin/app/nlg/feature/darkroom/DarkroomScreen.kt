package app.nlg.feature.darkroom

import app.nlg.core.design.rememberModeSwitch
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.IconButton
import app.nlg.core.design.NlgShapes
import app.nlg.core.design.nlgSliderColors
import androidx.activity.compose.BackHandler
import kotlin.math.roundToInt
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.Canvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.gestures.detectTransformGestures
import app.nlg.core.presets.PresetNames
import app.nlg.core.design.OverwritePresetDialog
import app.nlg.core.design.PresetKindIcon
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.nlg.core.design.SceneLight
import app.nlg.core.design.creativeLabel
import app.nlg.core.design.outputLabel
import app.nlg.core.engine.DarkroomSession
import app.nlg.core.engine.Viewfinder
import app.nlg.core.media.DevelopService
import app.nlg.core.media.DevelopState
import app.nlg.core.media.LookValues
import app.nlg.core.media.BokehLens
import app.nlg.core.media.RecipeBokeh
import app.nlg.core.engine.RecipeSettings
import app.nlg.core.presets.FilmLibrary
import app.nlg.core.presets.UserPreset
import kotlinx.coroutines.launch
import java.io.File
import app.nlg.core.design.R as DesignR
import app.nlg.core.design.NlgPage
import app.nlg.core.design.LocalProMode
import app.nlg.core.lookui.BokehLensPicker
import app.nlg.core.lookui.ChipLine
import app.nlg.core.lookui.DevelopControls
import app.nlg.core.lookui.EffectPick
import app.nlg.core.lookui.EffectsControls
import app.nlg.core.lookui.effectName
import app.nlg.core.lookui.shownEffects
import app.nlg.core.lookui.FilmInfo
import app.nlg.core.lookui.FilmPicker
import app.nlg.core.lookui.LightControls
import app.nlg.core.lookui.Look
import app.nlg.core.lookui.LookCard
import app.nlg.core.lookui.LookSection
import app.nlg.core.lookui.LookSectionTabs
import app.nlg.core.lookui.lookSectionChanged
import app.nlg.core.lookui.resetLookSection
import app.nlg.core.lookui.ModuleControls
import app.nlg.core.lookui.SectionHeading
import app.nlg.core.lookui.SettingsEdit
import app.nlg.core.lookui.TuneControls
import app.nlg.core.lookui.bokehLensHint
import app.nlg.core.lookui.R as LookuiR

/**
 * Development space (docs/12 M5, 04 §7): preview image from the DNG, look and all values of the parameter schema by
 * groups, origin and reset per value and group, groups from other films, own presets, A/B comparison,
 * before/after and "Entwickeln" (develop) in full quality.
 */
@Composable
fun DarkroomScreen(dng: File, onBack: () -> Unit, pro: Boolean = LocalProMode.current,
                   writeMode: ((pro: Boolean) -> Unit)? = null, onImport: ((android.net.Uri) -> Unit)? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Row "Pro" on the look card: switch like everywhere else (note with undo, docs/34 §2.3); null = no switch
    val snackbar = remember { SnackbarHostState() }
    val switchMode = writeMode?.let { rememberModeSwitch(snackbar, it) }
    val onPro = switchMode?.let { sw -> { sw(true, null) } }
    val c = remember { DarkroomController(context) }
    app.nlg.core.lookui.MonoOffHint(snackbar, c.monoOff) { c.monoOff = emptyList() }
    val service = c.service
    val library = c.library
    val full = pro  // Pro opens directly with all settings, Simple shows the look card (docs/34 §4)
    var naming by remember { mutableStateOf(false) }
    val developState by service.state.collectAsState()

    LaunchedEffect(dng) { c.open(dng) }
    DisposableEffect(Unit) { onDispose { c.closeSession() } }
    DisposableEffect(service) { onDispose { service.filmPreviews.release() } }
    val filmPreview: suspend (String) -> android.graphics.Bitmap? = remember(dng) { { film -> service.filmPreviews.load(dng, film) } }
    LaunchedEffect(c.ready) { c.renderJobs(dng) }

    val busy = (developState as? DevelopState.Developing)?.dng == dng
    // Prevents double triggering while the recipe is still being written (otherwise two developments and onBack twice)
    var starting by remember { mutableStateOf(false) }
    /** Write the recipe and develop in the background; back to the gallery. */
    fun developNow() {
        if (starting) return
        starting = true
        scope.launch {
            try { if (c.developNow(dng)) onBack() } finally { starting = false }
        }
    }
    LaunchedEffect(c.look, c.settings) { c.captureBase() }
    // Unsaved changes (look, controls or multiple exposure differ from the state at open): Back asks
    // as in the factory "Änderungen verwerfen?" (discard changes?), also for the system's back gesture
    val unsaved = c.unsaved
    var askDiscard by remember { mutableStateOf(false) }
    var afterDiscard by remember { mutableStateOf<(() -> Unit)?>(null) }  // after "Verwerfen" (discard); null = Back (e.g. "DNG importieren" (import DNG) asks only afterwards)
    var confirmDelete by remember { mutableStateOf<UserPreset?>(null) }
    val leave: () -> Unit = {
        if (unsaved) askDiscard = true
        else onBack()
    }
    BackHandler(enabled = unsaved) { askDiscard = true }
    val zoomState = c.zoomState
    LaunchedEffect(c.ready) { c.renderDetails() }
    var section by rememberSaveable { mutableStateOf(LookSection.FILM) }
    var menu by remember { mutableStateOf(false) }
    // Header like every subpage (docs/28 §3.1); "Entwickeln" (develop) stays visible while scrolling and does not wrap.
    // Menu "⋮": import DNG; in Pro also save and delete preset, as in "Meine Presets" (my presets)
    val pickDng = onImport?.let { rememberDngPicker(it) }
    NlgPage(stringResource(R.string.darkroom_title), leave, snackbarHost = { SnackbarHost(snackbar) }, actions = {
        if (full || pickDng != null) Box {
            val more = stringResource(R.string.darkroom_more_actions)
            IconButton(onClick = { menu = true }, modifier = Modifier.semantics { contentDescription = more }
                .testTag("darkroom_menu")) { Text("⋮", style = MaterialTheme.typography.titleLarge) }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                pickDng?.let { pick ->
                    DropdownMenuItem(text = { Text(stringResource(R.string.darkroom_import_dng)) },
                        onClick = {
                            menu = false
                            if (unsaved) { afterDiscard = pick; askDiscard = true } else pick()
                        }, modifier = Modifier.testTag("darkroom_import_dng"))
                }
                if (full) DropdownMenuItem(text = { Text(stringResource(R.string.darkroom_save_preset)) }, enabled = c.look != null && c.settings != null,
                    onClick = { menu = false; naming = true }, modifier = Modifier.testTag("darkroom_save_preset"))
                if (full) c.userPreset?.let { p ->
                    DropdownMenuItem(text = { Text(stringResource(R.string.darkroom_delete_preset, p.name)) }, onClick = {
                        menu = false
                        confirmDelete = p
                    })
                }
            }
        }
        Button(enabled = !busy && !starting && c.look != null && c.settings != null, onClick = ::developNow,
            modifier = Modifier.testTag("darkroom_develop").padding(end = 8.dp)) {
            Text(stringResource(R.string.darkroom_develop), maxLines = 1, softWrap = false)
        }
    }) { inner ->
    Column(Modifier.fillMaxSize().padding(inner).background(MaterialTheme.colorScheme.surface)) {
        // Image area black (to judge the image), controls below in the system colors
        // Press and hold: before (only after a short time so that a tap does not flash). Tap with bokeh: focus point
        // at that spot (fractions of the whole uncropped image, ContentScale.Fit taken into account)
        var boxSize by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
        // Zoom (pinch, pan, double tap back); from the point where the preview would be enlarged, a
        // sharp crop in full resolution on top of it
        Box(Modifier.fillMaxWidth().height(if (full) 300.dp else 360.dp).background(Color.Black).clipToBounds()
            .onSizeChanged { boxSize = it; c.detailBox = it }
            .pointerInput(Unit) {
                detectTransformGestures { centroid, pan, z, _ ->
                    val img = c.image ?: return@detectTransformGestures
                    zoomState.gesture(centroid, pan, z, boxSize, fitRect(boxSize, img.width, img.height))
                }
            }
            .pointerInput(full) {
                detectTapGestures(
                    onDoubleTap = { pos ->  // 100 % (one image pixel per screen pixel) at this spot, otherwise back
                        val img = c.image
                        if (img == null) zoomState.reset() else {
                            val fit = fitRect(boxSize, img.width, img.height)
                            val full = c.detailInfo?.let { d -> if ((c.info?.orientation ?: 1) in 5..8) d.fullHeight else d.fullWidth }
                            zoomState.toggle(pos, (full ?: img.width * 2) / fit.width, boxSize, fit)
                        }
                    },
                    onPress = {
                        val hold = scope.launch { kotlinx.coroutines.delay(BEFORE_DELAY_MS); c.showBefore = true }
                        tryAwaitRelease()
                        hold.cancel()
                        c.showBefore = false
                    },
                    onTap = { pos ->
                        val l = c.look ?: return@detectTapGestures
                        // Bokeh is only shown in the full view
                        val b = l.bokeh?.takeIf { full } ?: return@detectTapGestures
                        val img = c.image ?: return@detectTapGestures
                        focusAt(zoomState.toContent(pos, boxSize), boxSize, img.width, img.height)?.let { (cx, cy) ->
                            // Focus point in fractions of the whole image; the preview shows only the crop
                            val (fx, fy) = c.info?.let { uncroppedFraction(cx, cy, it) } ?: (cx to cy)
                            c.change(l.copy(bokeh = b.copy(focusX = fx, focusY = fy)))
                        }
                    },
                )
            }
            .testTag("darkroom_image"), contentAlignment = Alignment.Center) {
            val shown = when {
                c.showBefore -> c.before
                c.showB && c.compareImage != null -> c.compareImage
                else -> c.image
            }
            if (shown != null) Box(Modifier.fillMaxSize().graphicsLayer {
                scaleX = zoomState.zoom
                scaleY = zoomState.zoom
                translationX = zoomState.pan.x
                translationY = zoomState.pan.y
            }) {
                Image(shown.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                val d = c.detail
                // Crop only with current look and controls; a stale one briefly showed the old look
                if (d != null && shown === c.image && d.look == c.look && d.settings == c.settings &&
                    detailWanted(zoomState.zoom, boxSize, c.image)) {
                    Canvas(Modifier.fillMaxSize()) {
                        drawImage(d.bitmap.asImageBitmap(),
                            dstOffset = androidx.compose.ui.unit.IntOffset(d.rect.left.roundToInt(), d.rect.top.roundToInt()),
                            dstSize = androidx.compose.ui.unit.IntSize(d.rect.width.roundToInt(), d.rect.height.roundToInt()))
                    }
                }
            } else if (c.error != null) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.darkroom_open_failed), color = Color.White)
                TextButton(onClick = onBack, modifier = Modifier.testTag("darkroom_open_failed_back")) {
                    Text(stringResource(DesignR.string.common_back))
                }
            } else Text(stringResource(R.string.darkroom_loading), color = Color.White)
            val tag = when {
                c.showBefore -> stringResource(R.string.darkroom_before)
                c.compare != null && c.showB -> stringResource(R.string.darkroom_compare_b, c.compare!!.name)
                c.compare != null -> stringResource(R.string.darkroom_compare_a)
                else -> null
            }
            tag?.let {
                Text(it, color = Color.White, style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 10.dp)
                        .background(Color.Black.copy(alpha = 0.6f), NlgShapes.S).padding(horizontal = 12.dp, vertical = 6.dp))
            }
            // As in the factory: before at bottom left (press and hold, also in simple mode), at bottom right (full only) the comparison with another look
            val beforeLabel = stringResource(R.string.darkroom_before)
            // Press and hold shows "Vorher" (before); for accessibility additionally as a switch with a click action
            ImageChip(beforeLabel, Modifier.align(Alignment.BottomStart).padding(8.dp).semantics {
                contentDescription = beforeLabel
                role = Role.Switch
                toggleableState = ToggleableState(c.showBefore)
                onClick { c.showBefore = !c.showBefore; true }
            }
                .pointerInput(Unit) {
                    detectTapGestures(onPress = { c.showBefore = true; tryAwaitRelease(); c.showBefore = false })
                }.testTag("darkroom_before"))
            if (full) {
                val l = c.look
                val s = c.settings
                if (l != null && s != null) CompareOverlay(library, c.userPresets, c.compare, c.compareImage != null, c.showB,
                    Modifier.align(Alignment.BottomEnd).padding(8.dp),
                    onPick = { c.startCompare(it) }, onShowB = { c.showB = it },
                    onEnd = { c.endCompare(l, s) })
            }
        }
        val l = c.look
        val s = c.settings
        val d = c.defaults
        if (full) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)) else Spacer(Modifier.height(2.dp))
            if (l != null && s != null && d != null) {
                val b = c.base
                // Without bokeh only the multiple exposure remains in the "Foto" (photo) tab
                val tabs = if (app.nlg.core.engine.EngineFeatures.BOKEH || c.multi != null) LookSection.entries
                    else LookSection.entries - LookSection.PHOTO
                LookSectionTabs(tabs, section, changed = { sec ->
                    b != null && lookSectionChanged(sec, l, s, b.first, b.second)
                }, tagPrefix = "darkroom_tab_") { section = it }
                val edit = SettingsEdit(tap = { t -> c.settings?.let { c.change(s = t(it)) } })
                val onLook: (Look) -> Unit = { nl -> c.change(fitAdjustments(nl, library.schema, library::filmValues)) }
                // Every tab starts at the top (own scroll position per tab)
                val scroll = remember(section) { ScrollState(0) }
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll)
                    .padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    when (section) {
                        LookSection.FILM -> {
                            DarkroomStatus(l, s, d, c.userPreset, c.info, busy)
                            // Own presets (01 §2): the whole look at once
                            if (c.userPresets.isNotEmpty()) {
                                SectionHeading(stringResource(R.string.darkroom_own_presets), null)
                                ChipLine {
                                    for (p in c.userPresets) FilterChip(selected = c.userPreset?.id == p.id, onClick = { c.applyUserPreset(p) },
                                        label = { Text(p.name) },
                                        leadingIcon = { PresetKindIcon(user = true, color = MaterialTheme.colorScheme.onSurfaceVariant) })
                                }
                            }
                            // Same film picker as preset bar, factory and roll (docs/28 §3.2)
                            FilmPicker(library, l.film, tagPrefix = "darkroom_film_", onSelect = { id ->
                                c.clearUserPreset()
                                c.change(fitAdjustments(l.withFilm(library.film(id)), library.schema, library::filmValues))
                            })
                            FilmInfo(library, l.film)
                        }
                        LookSection.DEVELOP -> DevelopControls(library, l, s, "darkroom_", onLook, edit)
                        LookSection.LIGHT -> {
                            val i = c.info
                            LightControls(library, l, i?.let { stringResource(R.string.darkroom_light_info, it.lookCctK, it.measuredCctK) }, onLook)
                        }
                        LookSection.EFFECTS -> EffectsControls(library, l, onLook)
                        LookSection.TUNE -> TuneControls(library, l, s, d, c.userPreset, "darkroom_", edit) { nl, ns -> c.change(nl, ns) }
                        LookSection.MODULES -> ModuleControls(s, d, edit)
                        LookSection.PHOTO -> {
                            if (app.nlg.core.engine.EngineFeatures.BOKEH) {
                                BokehControls(l.bokeh, service.hasDepth(dng)) { c.change(l.copy(bokeh = it)) }
                                DepthRow(service, dng)
                            }
                            c.multi?.let { m ->
                                HorizontalDivider()
                                MultiControls(m) { nm ->
                                    c.changeMulti(nm, l, s)
                                }
                            }
                        }
                    }
                    if (b != null && lookSectionChanged(section, l, s, b.first, b.second)) Row {
                        TextButton(onClick = {
                            val (nl, ns) = resetLookSection(section, l, s, b.first, b.second, d)
                            if (nl.film != l.film) c.clearUserPreset()
                            // The effects of the photo as opened, with their recipe
                            val effects = section == LookSection.EFFECTS || section == LookSection.MODULES
                            c.change(nl, ns, exact = true, recipe = if (effects) c.recipe?.effects else c.effects)
                        }, modifier = Modifier.testTag("darkroom_reset_section")) {
                            Text(stringResource(LookuiR.string.factory_reset_section))
                        }
                    }
                }
            }
        } else
        Column(Modifier.fillMaxWidth().weight(1f).background(MaterialTheme.colorScheme.surface)
            .verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (l != null && s != null && d != null) {
                DarkroomStatus(l, s, d, c.userPreset, null, false)
                // Look card as in the factory (docs/34 §4.1)
                val kind = library.outputKind(l.output)
                val onFilm: (String) -> Unit = { id ->
                    c.clearUserPreset()
                    c.change(fitAdjustments(l.withFilm(library.film(id)), library.schema, library::filmValues))
                }
                LookCard(library, l.film, s, d, kind, onFilm = onFilm, onSpeed = onFilm, onSettings = { c.change(s = it) },
                    onPro = onPro, filmPreview = filmPreview, effects = EffectPick(l, c.effects, series = c.hasSeries,
                        onChange = { nl, ns -> c.change(nl, ns, exact = true) }, onPick = c::pickEffects,
                        onSaved = { c.change(exact = true, recipe = it) }))
            }
            if (busy) Text(stringResource(R.string.darkroom_developing))
            OutlinedButton(enabled = l != null && s != null, onClick = { naming = true },
                modifier = Modifier.testTag("darkroom_save_preset")) {
                Text(stringResource(R.string.darkroom_save_preset), maxLines = 1, softWrap = false)
            }
            c.userPreset?.let { p ->
                TextButton(onClick = { confirmDelete = p }) { Text(stringResource(R.string.darkroom_delete_preset, p.name)) }
            }
        }
    }
    }

    if (askDiscard) AlertDialog(onDismissRequest = { askDiscard = false; afterDiscard = null },
        title = { Text(stringResource(R.string.darkroom_discard_title)) },
        confirmButton = {
            TextButton(onClick = {
                val then = afterDiscard ?: onBack
                askDiscard = false
                afterDiscard = null
                then()
            }, modifier = Modifier.testTag("darkroom_discard")) {
                Text(stringResource(R.string.darkroom_discard))
            }
        },
        dismissButton = {
            TextButton(onClick = { askDiscard = false; afterDiscard = null }) { Text(stringResource(R.string.darkroom_keep_editing)) }
        })

    confirmDelete?.let { p ->
        AlertDialog(onDismissRequest = { confirmDelete = null },
            title = { Text(stringResource(R.string.darkroom_delete_preset_title, p.name)) },
            confirmButton = {
                TextButton(onClick = { confirmDelete = null; c.deleteUserPreset(p) },
                    modifier = Modifier.testTag("darkroom_delete_preset_confirm")) { Text(stringResource(R.string.darkroom_delete)) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text(stringResource(DesignR.string.common_cancel)) } })
    }

    if (naming) {
        val l = c.look
        val s = c.settings
        val d = c.defaults
        val recipe = if (l != null && s != null && d != null) shownEffects(l, s, d, c.effects) else null
        val filmName = library.films.firstOrNull { it.id == l?.film }?.name.orEmpty()
        val suggestion = recipe?.let { PresetNames.suggest(filmName, effectName(library, it.id, it.name), emptyList()) } ?: filmName
        var name by remember { mutableStateOf(suggestion) }
        // Own preset with the same name: overwrite after confirmation (docs/15 §4)
        var overwrite by remember { mutableStateOf<UserPreset?>(null) }
        fun store(confirmed: Boolean) {
            val clash = PresetNames.clash(name, library.userPresets.all())
            if (clash != null && !confirmed) {
                overwrite = clash
                return
            }
            // New preset from the darkroom's look, without unknowns (Spec §5.4): it contains what the darkroom
            // shows. An overwritten preset of the same name is replaced entirely; its unknowns belong to the old look.
            val p = UserPreset(id = clash?.id ?: UserPreset.newId(), name = name.trim(), look = l!!.toSpec(),
                settings = RecipeSettings.toNamed(s!!),
                createdAt = clash?.createdAt ?: System.currentTimeMillis(), order = clash?.order ?: 0, effects = recipe)
            library.userPresets.save(p)
            c.userPresetSaved(p)
            naming = false
        }
        overwrite?.let { o -> OverwritePresetDialog(o.name, onConfirm = { overwrite = null; store(true) }, onDismiss = { overwrite = null }) }
        AlertDialog(
            onDismissRequest = { naming = false },
            title = { Text(stringResource(R.string.darkroom_save_preset)) },
            text = {
                OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true,
                    label = { Text(stringResource(R.string.darkroom_preset_name)) }, modifier = Modifier.testTag("darkroom_preset_name"))
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank() && l != null && s != null, onClick = { store(false) }) {
                    Text(stringResource(R.string.darkroom_save))
                }
            },
            dismissButton = { TextButton(onClick = { naming = false }) { Text(stringResource(DesignR.string.common_cancel)) } },
        )
    }
}

private const val BEFORE_DELAY_MS = 150L

/** Tap on the image area → fractions of the image (ContentScale.Fit, centered); null outside the image. */
private fun focusAt(pos: androidx.compose.ui.geometry.Offset, box: androidx.compose.ui.unit.IntSize, w: Int, h: Int): Pair<Double, Double>? {
    if (box.width <= 0 || box.height <= 0 || w <= 0 || h <= 0) return null
    val scale = minOf(box.width.toFloat() / w, box.height.toFloat() / h)
    val ox = (box.width - w * scale) / 2f
    val oy = (box.height - h * scale) / 2f
    val fx = (pos.x - ox) / (w * scale)
    val fy = (pos.y - oy) / (h * scale)
    if (fx !in 0f..1f || fy !in 0f..1f) return null
    return fx.toDouble() to fy.toDouble()
}

/**
 * Blur from the depth map (docs/35 K6), only in Pro mode: lens from the list with groups and core images
 * (docs/42 §6.5), aperture, focus by tapping into the image; the half lens also has direction and position of the dividing line.
 * Without a depth map a hint (the "Tiefe berechnen" (compute depth) row is further below).
 */
@Composable
private fun BokehControls(bokeh: RecipeBokeh?, hasDepth: Boolean, onChange: (RecipeBokeh?) -> Unit) {
    SectionHeading(stringResource(R.string.darkroom_bokeh_title), null)
    if (!hasDepth) {
        Text(stringResource(R.string.darkroom_bokeh_needs_depth), style = MaterialTheme.typography.bodySmall)
        return
    }
    FilterChip(selected = bokeh == null, onClick = { onChange(null) }, label = { Text(stringResource(R.string.darkroom_bokeh_off)) },
        modifier = Modifier.testTag("bokeh_off"))
    BokehLensPicker(selected = bokeh?.lens, tagPrefix = "bokeh_") { lens ->
        onChange((bokeh ?: RecipeBokeh(lens.id, 2.0, 0.5, 0.5)).copy(lens = lens.id))
    }
    val b = bokeh ?: return
    val lens = BokehLens.of(b.lens)
    lens?.let { bokehLensHint(it) }?.let {
        Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("bokeh_hint"))
    }
    val stops = BokehLens.F_NUMBERS
    val index = stops.indices.minByOrNull { kotlin.math.abs(stops[it] - b.fNumber) } ?: 1
    Text(stringResource(LookuiR.string.darkroom_bokeh_aperture, stops[index].let { if (it % 1.0 == 0.0) it.toInt().toString() else String.format(java.util.Locale.getDefault(), "%.1f", it) }),
        style = MaterialTheme.typography.bodySmall)
    androidx.compose.material3.Slider(value = index.toFloat(), colors = nlgSliderColors(), valueRange = 0f..(stops.size - 1).toFloat(), steps = stops.size - 2,
        onValueChange = { v -> stops.getOrNull(kotlin.math.round(v).toInt())?.takeIf { it != b.fNumber }?.let { onChange(b.copy(fNumber = it)) } },
        modifier = Modifier.testTag("bokeh_aperture"))
    if (lens?.hasSplit == true) SplitControls(b, onChange)
    Text(stringResource(R.string.darkroom_bokeh_focus_hint), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/**
 * Controls of the half lens (docs/42 §3.10): direction toward the image half that lies closer to focus (in steps of 15°; 0° right,
 * 90° down, 180° left, 270° up), and position of the dividing line (0 = image center).
 */
@Composable
private fun SplitControls(b: RecipeBokeh, onChange: (RecipeBokeh?) -> Unit) {
    val step = (((b.splitAngleDeg / 15.0).let { kotlin.math.round(it).toInt() } % 24) + 24) % 24
    val direction = when (step * 15) {
        0 -> stringResource(R.string.darkroom_bokeh_split_right)
        90 -> stringResource(R.string.darkroom_bokeh_split_bottom)
        180 -> stringResource(R.string.darkroom_bokeh_split_left)
        270 -> stringResource(R.string.darkroom_bokeh_split_top)
        else -> stringResource(R.string.darkroom_bokeh_split_degrees, step * 15)
    }
    Text(stringResource(R.string.darkroom_bokeh_split_near, direction), style = MaterialTheme.typography.bodySmall)
    androidx.compose.material3.Slider(value = step.toFloat(), colors = nlgSliderColors(), valueRange = 0f..23f, steps = 22,
        onValueChange = { v -> kotlin.math.round(v).toInt().takeIf { it != step }?.let { onChange(b.copy(splitAngleDeg = it * 15.0)) } },
        modifier = Modifier.testTag("bokeh_split_angle"))
    Text(stringResource(R.string.darkroom_bokeh_split_pos), style = MaterialTheme.typography.bodySmall)
    androidx.compose.material3.Slider(value = b.splitPos.toFloat(), colors = nlgSliderColors(), valueRange = -0.8f..0.8f,
        onValueChange = { v -> (kotlin.math.round(v * 20f) / 20.0).takeIf { it != b.splitPos }?.let { onChange(b.copy(splitPos = it)) } },
        modifier = Modifier.testTag("bokeh_split_pos"))
}

/** The steps of "Tiefe berechnen" (compute depth). */
private enum class DepthStep { MISSING, RUNNING, DONE, FAILED }

/**
 * Row for recomputing the depth for older photos (docs/37 §7). It appears only if no depth map is stored for [dng]
 * yet. Without a loaded model it shows a hint to the settings instead.
 */
@Composable
private fun DepthRow(service: DevelopService, dng: File) {
    val scope = rememberCoroutineScope()
    var step by remember(dng) { mutableStateOf(if (service.hasDepth(dng)) null else DepthStep.MISSING) }
    val current = step ?: return
    if (!service.depthModelReady() && current == DepthStep.MISSING) {
        Text(stringResource(R.string.darkroom_depth_no_model), style = MaterialTheme.typography.bodySmall)
        return
    }
    HorizontalDivider()
    when (current) {
        DepthStep.MISSING, DepthStep.FAILED -> {
            Text(stringResource(if (current == DepthStep.FAILED) R.string.darkroom_depth_failed else R.string.darkroom_depth_missing),
                style = MaterialTheme.typography.bodySmall,
                color = if (current == DepthStep.FAILED) MaterialTheme.colorScheme.error else Color.Unspecified)
            OutlinedButton(onClick = {
                step = DepthStep.RUNNING
                scope.launch { step = if (service.computeDepth(dng)) DepthStep.DONE else DepthStep.FAILED }
            }, modifier = Modifier.testTag("darkroom_depth")) {
                Text(stringResource(R.string.darkroom_depth_compute), maxLines = 1, softWrap = false)
            }
        }
        DepthStep.RUNNING -> Text(stringResource(R.string.darkroom_depth_running), style = MaterialTheme.typography.bodySmall)
        DepthStep.DONE -> Text(stringResource(R.string.darkroom_depth_done), style = MaterialTheme.typography.bodySmall)
    }
}

/** State of the look: original or adjusted, own preset, in Pro mode "Schätzung" (estimate) for the light; plus "wird entwickelt" (being developed). */
@Composable
private fun DarkroomStatus(l: Look, s: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings, userPreset: UserPreset?,
                           info: DarkroomSession.Info?, busy: Boolean) {
    val original = LookValues.isOriginal(s, d, l.adjustments, l.filter, l.aging)
    Text(
        stringResource(if (original) R.string.darkroom_status_original else R.string.darkroom_status_adjusted) +
            (userPreset?.let { stringResource(R.string.darkroom_status_user, it.name) } ?: "") +
            (if (info?.status == "estimate") stringResource(R.string.darkroom_status_estimate) else ""),
        style = MaterialTheme.typography.titleSmall, modifier = Modifier.testTag("darkroom_status"),
    )
    if (busy) Text(stringResource(R.string.darkroom_developing), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Small button on the image (like the buttons above the factory's viewfinder image); [selected] highlighted. */
@Composable
private fun ImageChip(text: String, modifier: Modifier, selected: Boolean = false) {
    val cs = MaterialTheme.colorScheme
    Text(text, color = if (selected) cs.onPrimary else Color.White, style = MaterialTheme.typography.labelLarge,
        modifier = modifier.clip(NlgShapes.M).background(if (selected) cs.primary else Color.Black.copy(alpha = 0.45f))
            .padding(horizontal = 14.dp, vertical = 8.dp))
}

/** A/B comparison (04 §7) on the image: choose a second preset (film or own), then switch between A and B. */
@Composable
private fun CompareOverlay(library: FilmLibrary, userPresets: List<UserPreset>, compare: Compare?, ready: Boolean, showB: Boolean,
                           modifier: Modifier, onPick: (Compare) -> Unit, onShowB: (Boolean) -> Unit, onEnd: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (compare != null) {
            ImageChip(stringResource(R.string.darkroom_ab_a), Modifier.clickable { onShowB(false) }, selected = !showB)
            ImageChip(stringResource(R.string.darkroom_ab_b), Modifier.clickable(enabled = ready) { onShowB(true) }
                .testTag("darkroom_show_b"), selected = showB)
            val end = stringResource(R.string.darkroom_compare_end)
            ImageChip("✕", Modifier.semantics { contentDescription = end }.clickable(onClick = onEnd).testTag("darkroom_compare_end"))
        }
        Box {
            ImageChip(stringResource(if (compare == null) R.string.darkroom_compare_short else R.string.darkroom_compare_other),
                Modifier.clickable { open = true }.testTag("darkroom_compare"))
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                for (p in userPresets) DropdownMenuItem(text = { Text(p.name) }, onClick = {
                    open = false
                    onPick(Compare(p.name, Look.of(p), LookValues.settingsOf(p)))
                })
                for (f in library.films) DropdownMenuItem(text = { Text(f.name) }, onClick = {
                    open = false
                    onPick(Compare(f.name, Look(f.id, f.defaultOutput, SceneLight.AUTO, null, null, false), null))
                })
            }
        }
    }
}
