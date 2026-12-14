package app.nlg.feature.viewfinder

import app.nlg.core.design.rememberModeSwitch
import android.Manifest
import android.content.pm.PackageManager
import android.view.SurfaceView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.offset
import app.nlg.core.design.ViewfinderTheme
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import app.nlg.core.media.PhotoFrame
import app.nlg.core.presets.UserPreset
import app.nlg.core.lookui.LookSection
import app.nlg.core.settings.Grid
import app.nlg.core.settings.Horizon
import app.nlg.core.settings.PreviewMode
import app.nlg.core.settings.UiMode
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.TextButton
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.nlg.core.settings.SettingsRepository
import kotlinx.coroutines.delay
import app.nlg.core.design.R as DesignR

/**
 * Viewfinder (docs/07): camera image via the engine onto the SurfaceView, above it the simple view (docs/14) or the
 * Presets Factory (docs/15). On switching, the surface stays at its place in the tree: camera and film preview keep
 * running. [editPreset]: when opening, edit this own preset in the factory right away (from "Meine Presets" (my presets)).
 */
@Composable
fun ViewfinderScreen(onBack: () -> Unit = {}, onGallery: () -> Unit = {}, onSettings: () -> Unit = {},
                     onPresets: () -> Unit = {}, onDarkroom: () -> Unit = {}, editPreset: String? = null,
                     onEditStarted: () -> Unit = {}) {
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) { if (!granted) launcher.launch(Manifest.permission.CAMERA) }

    if (!granted) {
        Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(24.dp)) {
            Text(stringResource(R.string.viewfinder_permission_rationale))
            Button(onClick = { launcher.launch(Manifest.permission.CAMERA) }) { Text(stringResource(R.string.viewfinder_grant_permission)) }
            Button(onClick = onBack) { Text(stringResource(DesignR.string.common_back)) }
        }
        return
    }

    val secureSince = app.nlg.core.design.LocalSecureSince.current  // lock screen: no partial exposures from before
    // Built off the main thread (Vulkan device, camera list, partial exposures from disk); until then the screen stays
    // black. Released on leaving, also if it was finished only after leaving.
    val controller by produceState<Result<ViewfinderController>?>(null) {
        val appContext = context.applicationContext
        var made: ViewfinderController? = null
        try {
            value = withContext(Dispatchers.Default) {
                runCatching { ViewfinderController(appContext, secureSince) }.onSuccess { made = it }
            }
            awaitCancellation()
        } finally {
            made?.release()
        }
    }
    val created = controller ?: run {
        Box(Modifier.fillMaxSize().background(Color.Black))
        return
    }
    val c = created.getOrElse {
        Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(24.dp)) {
            Text(stringResource(R.string.viewfinder_unavailable, it.message.orEmpty()), color = MaterialTheme.colorScheme.error)
            Button(onClick = onBack) { Text(stringResource(DesignR.string.common_back)) }
        }
        return
    }

    val scope = rememberCoroutineScope()
    val film = remember(c) { FilmState(c, scope, LookMemory(context)) }
    val settingsRepo = remember { SettingsRepository.get(context) }
    val settings by settingsRepo.settings.collectAsState()
    val hints = remember { HintState() }
    // Saved: a configuration change (font size, dark mode) rebuilds the activity, the factory stays open
    var factory by rememberSaveable(saver = FactoryState.saver(c, film)) { mutableStateOf<FactoryState?>(null) }
    LaunchedEffect(factory) {
        val s = factory ?: return@LaunchedEffect
        s.pending?.let { s.pending = null; film.restore(it) }
    }
    // Remember the last look (docs/22 §2): on leaving the app (ON_STOP) and the viewfinder. With the factory open its
    // starting point counts, not the state just tried out.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, film) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) {
                film.remember(factory?.base ?: film.snapshot())
                // Quick access applies only until leaving (docs/22 §5); in the factory the state of the editing stays
                if (factory == null) film.resetQuick()
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            film.remember(factory?.base ?: film.snapshot())
        }
    }
    var menu by rememberSaveable { mutableStateOf(false) }  // menu: mode, settings, gallery, presets, About NLG

    // Mode (docs/34 §2.3): the controller follows the settings itself (SettingsRepository.uiMode)
    val pro = settings.activeUiMode == UiMode.PRO
    val snackbar = remember { SnackbarHostState() }
    val view = LocalView.current
    var askDiscardDouble by remember { mutableStateOf(false) }
    val undo = stringResource(DesignR.string.mode_undo)
    // Camera failed, also after the automatic retry: otherwise the viewfinder would stay black without explanation
    val cameraLost = stringResource(R.string.viewfinder_error_camera_lost)
    val cameraError = c.cameraError
    LaunchedEffect(cameraError) {
        if (cameraError != null) {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(cameraLost, duration = SnackbarDuration.Long)
        }
    }
    app.nlg.core.lookui.MonoOffHint(snackbar, film.monoOff) { film.monoOff = emptyList() }
    val switchMode = rememberModeSwitch(snackbar) { p ->
        settingsRepo.updateAsync { it.copy(uiMode = if (p) UiMode.PRO else UiMode.SIMPLE) }
    }
    fun applyMode(toPro: Boolean, then: () -> Unit = {}) {
        if (toPro && !UiMode.SWITCH_VISIBLE) return  // Pro is hidden: writing it would have no effect
        val message = context.resources.getString(modeMessage(toPro, rollLoaded = c.roll != null, longChosen = c.longChosen))
        switchMode(toPro, message)
        then()
    }
    /** Switch from the menu: before Simple, have a running double exposure discarded first. */
    fun requestMode(toPro: Boolean) {
        if (!toPro && c.doubleDone > 0 && !c.lookIsMulti(film.adjustments.modules)) askDiscardDouble = true
        else applyMode(toPro)
    }
    // Switched to Simple from the settings while a double exposure is open: ask now. Not for a multiple exposure block
    // of the look ("doppel"/"dreifach"): it also works in Simple.
    LaunchedEffect(pro, c.doubleDone) {
        if (!pro && c.doubleDone > 0 && !c.lookIsMulti(film.adjustments.modules)) askDiscardDouble = true
    }
    // Cancel: back to Pro, but only while the switch exists; otherwise only close the dialog
    val cancelDiscard = { askDiscardDouble = false; if (!pro && UiMode.SWITCH_VISIBLE) applyMode(true) }
    if (askDiscardDouble) SystemAlertDialog(onDismissRequest = cancelDiscard,
        title = { Text(stringResource(DesignR.string.mode_discard_double_title)) },
        text = { Text(stringResource(DesignR.string.mode_discard_double_text)) },
        confirmButton = {
            TextButton(onClick = {
                askDiscardDouble = false
                scope.launchLogged {
                    c.discardDouble()  // waits for a running capture
                    if (pro) applyMode(false)
                }
            }, modifier = Modifier.testTag("discard_double")) { Text(stringResource(DesignR.string.mode_discard)) }
        },
        dismissButton = {
            TextButton(onClick = cancelDiscard) {
                Text(stringResource(DesignR.string.common_cancel))
            }
        })

    /** Open the factory (docs/15 §2): with an own preset, a film or the current look as the starting point. */
    fun openFactory(mode: FactoryMode, preset: UserPreset? = null, filmId: String? = null) {
        when {
            preset != null -> film.chooseUser(preset)
            filmId != null -> film.choosePlain(filmId)
            mode == FactoryMode.NEW -> film.choosePlain(film.selected ?: c.filmLibrary.defaultFilm)
            else -> film.ensureFilm()
        }
        factory = FactoryState(mode, preset)
    }
    LaunchedEffect(editPreset) {
        val id = editPreset ?: return@LaunchedEffect
        c.filmLibrary.userPresets.all().firstOrNull { it.id == id }?.let { openFactory(FactoryMode.EDIT, preset = it) }
        onEditStarted()
    }
    // Back in the factory like "Abbrechen" (cancel)
    BackHandler(enabled = factory != null) {
        val s = factory ?: return@BackHandler
        if (s.changed(film)) s.asking = true else { s.base?.let(film::restore); factory = null }
    }

    if (menu) ViewfinderMenu(pro, onMode = { requestMode(it) }, onDismiss = { menu = false }, onSettings = onSettings,
        onGallery = onGallery, onPresets = onPresets, onDarkroom = onDarkroom) {
        DoubleChip(c, inMenu = true)
        RollChip(c, inMenu = true)
    }

    // Every touch counts as interaction: viewfinder at full frame rate again (docs/07 §9)
    val touch = Modifier.pointerInput(c) {
        awaitPointerEventScope {
            while (true) {
                awaitPointerEvent(PointerEventPass.Initial)
                c.activity()
            }
        }
    }
    // "Sucher ohne Film" (viewfinder without film) overrides the preview tier without changing it
    LaunchedEffect(settings.preview, settings.rawViewfinder) {
        c.setPreviewMode(if (settings.rawViewfinder) app.nlg.core.settings.PreviewMode.OFF else settings.preview)
    }
    LaunchedEffect(settings.hqPreview) { c.setHqPreview(settings.hqPreview) }
    LaunchedEffect(settings.aspect) { c.setFrameAspect(settings.aspect) }
    LaunchedEffect(settings.autoFocus) { c.setAutoFocusMode(settings.autoFocus) }
    val horizon = rememberHorizon(settings.horizon != Horizon.OFF)
    LaunchedEffect(horizon) { c.rollProvider = { horizon?.takeIf { !it.flat }?.roll } }  // flat: roll angle undetermined

    ViewfinderTheme { Box(Modifier.fillMaxSize().background(Color.Black).then(touch)) {
        // Viewfinder surface in the aspect ratio of the sensor: the whole image is visible, the format as a mask above it. It
        // always stands at the same place in the tree, only position and size change: no reopening of the camera.
        val sensor = c.previewSize
        val ratio = minOf(sensor.width, sensor.height).toFloat() / maxOf(sensor.width, sensor.height)
        // long : short side of what the photo shows. Without film in the viewfinder the strip is not visible: one frame
        val format = when {
            !c.strip -> settings.aspect.ratio
            settings.rawViewfinder || settings.preview == PreviewMode.OFF -> PhotoFrame.STRIP_CELL
            else -> PhotoFrame.STRIP.ratio
        }
        LaunchedEffect(format, ratio) {  // faces count only in the visible format (docs/18 §2.1)
            // Photo booth: every frame of the strip shows the middle 5:4 of the camera image over its whole short side
            val r = formatRect(androidx.compose.ui.geometry.Size(ratio, 1f), if (c.strip) PhotoFrame.STRIP_CELL else format)
            c.faceArea = ViewArea(r.left / ratio, r.top, r.right / ratio, r.bottom)
        }
        val f = factory
        val density = LocalDensity.current
        val statusTop = WindowInsets.statusBars.getTop(density)
        var screen by remember { mutableStateOf(IntSize.Zero) }
        var bottomPanel by remember { mutableIntStateOf(0) }
        // Height of the factory header (without status bar); grows with a large font beyond FACTORY_TOP_BAR
        var factoryTopBar by remember { mutableStateOf(FACTORY_TOP_BAR) }
        // Simple view (docs/14 §2.1): the format fills the width or, if the height is not enough, the space
        // between status bar and control bar; the header lies above the image. The camera image is larger than
        // the surface for this; what lies outside the format is covered by the mask or lies outside the screen.
        val fit = if (f == null && screen.width > 0) {
            val top = statusTop
            val bottom = if (bottomPanel > 0) bottomPanel else (screen.height * 0.3f).toInt()
            simpleFit(screen, top, bottom, ratio, format)
        } else null
        val place = when {
            f != null && f.imageFull -> factoryImageArea(full = true, ratio, factoryTopBar)
            // Fitted (default): the format (not the whole camera image) fills the width and stands centered in the
            // image area; what protrudes lies outside the screen or under header and sheet
            f != null -> factoryImageArea(full = false, ratio, factoryTopBar).layout { m, cons ->
                val r = formatRect(androidx.compose.ui.geometry.Size(ratio, 1f), format)
                // The strip is too narrow to fill the width: its whole length over the height, centered sideways
                val w = (if (c.strip) cons.maxHeight * ratio / r.height else cons.maxWidth * ratio / r.width).roundToInt()
                val h = (w / ratio).roundToInt()
                val p = m.measure(Constraints.fixed(w, h))
                layout(cons.maxWidth, cons.maxHeight) {
                    p.place((cons.maxWidth / 2f - r.center.x / ratio * w).roundToInt(), (cons.maxHeight / 2f - r.center.y * h).roundToInt())
                }
            }
            fit != null -> Modifier.fillMaxSize().layout { m, cons ->
                val p = m.measure(Constraints.fixed(fit.surface.width, fit.surface.height))
                layout(cons.maxWidth, cons.maxHeight) { p.place(fit.surfaceAt) }
            }
            else -> Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.statusBars).padding(top = SIMPLE_TOP_BAR)
                .fillMaxWidth().aspectRatio(ratio)
        }
        Box(Modifier.fillMaxSize().onSizeChanged { screen = it }) {
            Box(place.cameraGestures(c, hints)) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    // Screen stays on: otherwise switching off the display aborts long exposures
                    factory = { ctx -> SurfaceView(ctx).apply { keepScreenOn = true; holder.addCallback(c) } },
                )
                // No grid on the strip: it would divide the four frames as if they were one
                ViewfinderOverlay(format, if (c.strip) Grid.OFF else settings.grid, settings.gridDiagonals && !c.strip,
                    settings.horizon, horizon)
                FocusRing(c, hints)
                if (f == null && fit == null) SimpleImageControls(c, film, hints, pro)
            }
            // Control in the visible image area (fitted, the camera image protrudes under header and sheet)
            if (f != null) Box(factoryImageArea(f.imageFull, ratio, factoryTopBar)) { FactoryImageControls(film, f) }
            // Controls and zoom at the visible format, not at the larger camera image; for the narrow strip over the
            // whole screen width, at the edges of the screen: in the strip they would cover it
            if (f == null && fit != null) {
                val box = if (c.strip) IntSize(screen.width, fit.format.height) else fit.format
                val at = if (c.strip) IntOffset(0, fit.formatAt.y) else fit.formatAt
                Box(Modifier.layout { m, _ ->
                    val p = m.measure(Constraints.fixed(box.width, box.height))
                    layout(box.width, box.height) { p.place(0, 0) }
                }.offset { at }) {
                    SimpleImageControls(c, film, hints, pro)
                }
            }
        }
        if (f == null) {
            SimpleViewfinder(c, film, hints, pro, onFactory = { mode, preset, filmId -> openFactory(mode, preset, filmId) },
                onGallery = onGallery, onSettings = { menu = true }, onBottomHeight = { bottomPanel = it },
                onOpenInPro = { applyMode(true) { openFactory(FactoryMode.TRY) } },
                onEffects = {
                    openFactory(FactoryMode.TRY)
                    factory?.apply { section = LookSection.EFFECTS; showEffects = true }
                },
                onLookReset = { before, text ->
                    scope.launch {
                        snackbar.currentSnackbarData?.dismiss()
                        val r = snackbar.showSnackbar(text, undo, duration = SnackbarDuration.Short)
                        if (r == SnackbarResult.ActionPerformed) film.restore(before)
                    }
                })
        } else {
            PresetFactory(c, film, f, pro, onClose = { factory = null }, onPro = { applyMode(true) },
                onTopBarHeight = { factoryTopBar = it })
        }
        // Factory: above the navigation bar (edge-to-edge); the simple view's bottom panel already contains it
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter)
            .then(if (f != null) Modifier.windowInsetsPadding(WindowInsets.navigationBars) else Modifier)
            .padding(bottom = with(density) { (if (f == null) bottomPanel else 0).toDp() } + 8.dp))
    } }
}

/** Image area of the factory under the header: full = in the aspect ratio of the sensor, otherwise full width. */
@Composable
private fun BoxScope.factoryImageArea(full: Boolean, ratio: Float, topBar: Dp): Modifier =
    Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.statusBars).padding(top = topBar)
        .height(FACTORY_IMAGE).then(if (full) Modifier.aspectRatio(ratio, matchHeightConstraintsFirst = true) else Modifier.fillMaxWidth())

/**
 * Snackbar text after a mode switch (docs/34 §2.3): in Simple it names what stops, a loaded roll (paused) and a chosen
 * long exposure (off).
 */
internal fun modeMessage(toPro: Boolean, rollLoaded: Boolean, longChosen: Boolean): Int = when {
    toPro -> DesignR.string.mode_pro_on
    rollLoaded && longChosen -> DesignR.string.mode_simple_on_roll_long
    rollLoaded -> DesignR.string.mode_simple_on_roll
    longChosen -> DesignR.string.mode_simple_on_long
    else -> DesignR.string.mode_simple_on
}

/** Status line of the last capture. */
@Composable
internal fun captureText(state: CaptureState): String? = when (state) {
    CaptureState.Idle -> null
    CaptureState.Capturing -> stringResource(R.string.viewfinder_capture_capturing)
    CaptureState.Developing -> stringResource(R.string.viewfinder_capture_developing)
    is CaptureState.Exposure -> stringResource(R.string.viewfinder_capture_exposure, state.done, state.total)
    is CaptureState.Saved -> stringResource(R.string.viewfinder_capture_saved, state.millis / 1000.0)
    is CaptureState.Exposed -> stringResource(R.string.viewfinder_capture_exposed, state.frame, state.length)
    is CaptureState.Failed -> stringResource(R.string.viewfinder_capture_failed, state.message)
}

/** Position of the camera image in the simple view: surface of the camera image and the format, in pixels of the screen. */
internal data class SimpleFit(val surface: IntSize, val surfaceAt: IntOffset, val format: IntSize, val formatAt: IntOffset)

/**
 * Format as large as possible (docs/14 §2.1): full width, centered between [top] and the bottom edge minus [bottom].
 * If the height is not enough there, it protrudes upward under the status bar and connects at the bottom to the control bar;
 * only if the whole space above the control bar is not enough either, the height determines the size.
 * [ratio]: width : height of the camera image (portrait); [format]: long : short side of the photo.
 */
internal fun simpleFit(screen: IntSize, top: Int, bottom: Int, ratio: Float, format: Double): SimpleFit {
    val avail = (screen.height - top - bottom).coerceAtLeast(1)
    val r = formatRect(Size(ratio, 1f), format)
    val fw = r.width / ratio
    val fh = r.height
    val formatWh = r.width / r.height
    val below = (screen.height - bottom).coerceAtLeast(1)
    val wf = minOf(screen.width.toFloat(), below * formatWh)
    val hf = wf / formatWh
    val ws = wf / fw
    val hs = hf / fh
    val fx = (screen.width - wf) / 2f
    val fy = if (hf <= avail) top + (avail - hf) / 2f else below - hf
    val sx = fx - r.left / ratio * ws
    val sy = fy - r.top * hs
    return SimpleFit(IntSize(ws.roundToInt(), hs.roundToInt()), IntOffset(sx.roundToInt(), sy.roundToInt()),
        IntSize(wf.roundToInt(), hf.roundToInt()), IntOffset(fx.roundToInt(), fy.roundToInt()))
}
