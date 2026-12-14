package app.nlg.feature.viewfinder

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import android.view.SurfaceHolder
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.nlg.core.camera.DeviceOrientation
import app.nlg.core.camera.HdrPlan
import app.nlg.core.settings.HdrMode
import app.nlg.core.camera.ZoomStops
import app.nlg.core.lookui.shownEffects
import app.nlg.core.lookui.Look
import app.nlg.core.media.PhotoFrame
import app.nlg.core.media.RecipeFocus
import app.nlg.core.camera.CameraCapabilities
import app.nlg.core.camera.CameraProbe
import app.nlg.core.camera.Tier
import app.nlg.core.camera.TierClassifier
import app.nlg.core.camera.ViewfinderCamera
import app.nlg.core.engine.ModuleInputs
import app.nlg.core.engine.get
import app.nlg.core.engine.Viewfinder
import app.nlg.core.engine.RecipeSettings
import app.nlg.core.presets.Adjustments
import app.nlg.core.presets.EffectLabel
import app.nlg.core.presets.FilmLibrary
import app.nlg.core.presets.LookSpec
import app.nlg.core.presets.UserPreset
import app.nlg.core.settings.AutoFocusMode
import app.nlg.core.settings.PreviewMode
import kotlin.math.pow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Connects SurfaceView, camera and engine. Lives as long as the viewfinder screen; the camera runs only while
 * a surface exists. Regulates quality tier, frame rate and ADPF hints (docs/07 §9, 08 §6).
 */
class ViewfinderController(private val context: Context, secureSince: Long? = null) : SurfaceHolder.Callback {
    // Errors of a launched job (e.g. full storage, engine) are logged instead of ending the app
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main +
        CoroutineExceptionHandler { _, t -> Log.e(TAG, "Viewfinder job failed", t) })
    private val viewfinder: Viewfinder = Viewfinder.create()
    // Volatile: the preview thread of a closing camera checks whether it is still the current one
    @Volatile private var camera: ViewfinderCamera? = null
    private var startJob: Job? = null
    // Closes cameras off the main thread (ViewfinderCamera.close joins its threads, up to 4 s); the next start waits
    private val cameraCloser = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "nlg-camera-close").apply { isDaemon = true }
    }
    private var closing: java.util.concurrent.Future<*>? = null

    /** Blocks until the last closed camera has released its threads and readers. */
    private fun awaitCameraClosed() {
        runCatching { closing?.get() }.onFailure { Log.w(TAG, "camera close", it) }
    }
    private var holder: SurfaceHolder? = null
    private var naturalWidth = 0
    private var naturalHeight = 0
    private var fixedSize = false

    private val allCameras: List<CameraCapabilities> = CameraProbe(context).cameras()

    /** Running camera: first the first rear camera; "Kamera wechseln" (switch camera) switches to the opposite side (docs/14 §6.4). */
    var cameraInfo: CameraCapabilities? by mutableStateOf(allCameras.firstOrNull { it.facing == "back" } ?: allCameras.firstOrNull())
        private set

    /**
     * Camera on the other side that one can switch to: with raw if the running one delivers raw (the capture
     * always develops from the raw); null = no switching.
     */
    val otherCamera: CameraCapabilities?
        get() {
            val cur = cameraInfo ?: return null
            val side = allCameras.filter { it.facing != cur.facing && it.facing in setOf("back", "front") }
            return side.firstOrNull { it.hasRaw } ?: side.firstOrNull().takeIf { !cur.hasRaw }
        }

    /** Switch to the camera on the opposite side; zoom and focus start anew. */
    fun switchCamera() {
        if (capture.cameraBusy.value) return  // not in the middle of a capture (long exposure, series)
        val next = otherCamera ?: return
        activity()
        cameraInfo = next
        light.forget()  // different color matrices: estimate of the light anew
        zoomState.floatValue = 1f
        focusTracker.clearFocus()
        focusTracker.dropAutoPoint()  // faces of the old camera no longer apply; the new one decides itself (facesForFocus)
        val h = holder ?: return
        retried = false  // new camera: an automatic retry again
        stopCamera()
        startCamera(h)
    }

    // --- Zoom (docs/14 §4.1) ---------------------------------------------------------------------------------
    /** Zoom ratio at the viewfinder (1 = main camera). */
    private val zoomState = androidx.compose.runtime.mutableFloatStateOf(1f)
    val zoom: Float get() = zoomState.floatValue

    /** Steps of the zoom pill for the running camera. */
    val zoomStops: List<Float> get() = cameraInfo?.zoomStops ?: listOf(1f)

    /** Smallest and largest ratio; null = no zoom. */
    val zoomRange: Pair<Float, Float>? get() = cameraInfo?.zoomRange

    fun setZoom(ratio: Float) {
        val r = zoomRange?.let { ratio.coerceIn(it.first, it.second) } ?: 1f
        activity()
        zoomState.floatValue = r
        camera?.setZoom(r)
    }

    // --- HDR (docs/16) ----------------------------------------------------------------------------------------
    private val hdr = HdrPlanner(viewfinder, onEvChanged = { applyFilmSettings() })
    private val motion = MotionTracker(context.getSystemService(android.hardware.SensorManager::class.java)) { now ->
        quality.activity(now)
    }

    /** Chosen HDR method for the next capture, renewed every 0.5 s (display in the header). */
    val hdrPlan: HdrPlan get() = hdr.plan
    /** Night weight 0 … 1 of the scene (in tenths), for the hint with HDR switched off. */
    val night: Double get() = hdr.night
    /** M1: underexposure currently set on the camera (the viewfinder compensates for it). */
    val hdrEvApplied: Double get() = hdr.evApplied

    /** HDR modes that the current camera really executes (selection in the header, docs/16 §4.1). */
    fun hdrModes(): List<HdrMode> = hdr.modes(camera)

    // --- Mode (docs/34) ---------------------------------------------------------------------------------------
    private val settingsRepo = app.nlg.core.settings.SettingsRepository.get(context)

    /** Simple or Pro: follows the effective mode of the settings ([SettingsRepository.uiMode], [setUiMode]). */
    var uiMode by mutableStateOf(settingsRepo.uiMode.value)
        private set

    /** Capture techniques as they apply to the next capture ([effectiveCapture]). */
    private val effective: CaptureChoices
        get() = settingsRepo.current.let { st ->
            effectiveCapture(CaptureChoices(st.hdr, storedLong, storedDouble, loadedRoll, st.hdrSimpleOff), uiMode)
        }

    /**
     * Switch mode: double exposure and roll then apply per [effectiveCapture]. The chosen values
     * stay; in Pro they apply again (the roll then chooses its film again).
     */
    private suspend fun setUiMode(mode: app.nlg.core.settings.UiMode) {
        if (mode == uiMode) return
        uiMode = mode
        applyBokeh()
        double.applyBalance()
        double.applyGhostPose()
        if (storedDouble != null) reselect()
        if (loadedRoll != null && mode == app.nlg.core.settings.UiMode.PRO) refreshRoll() else applyFilmSettings()
    }

    /** A roll is loaded but paused in simple mode (docs/34 §2.3). */
    val rollPaused: Boolean get() = loadedRoll != null && roll == null

    /** Long exposure is chosen in Pro (does not apply in simple mode). */
    val longChosen: Boolean get() = storedLong != null

    // --- Film roll (docs/23) ------------------------------------------------------------------------------------
    private val rollState = RollState(app.nlg.core.media.RollService.get(context))
    private val loadedRoll: app.nlg.core.media.Roll? get() = rollState.loaded

    /** Loaded roll; null = none or paused in simple mode. */
    val roll: app.nlg.core.media.Roll? get() = effective.roll

    /** Re-read the loaded roll and choose its film (start, after a capture). */
    suspend fun refreshRoll() {
        rollState.reload()
        val r = roll
        if (r != null && (selection?.film != r.film || selection?.output != r.output)) selectFilm(r.film, r.output)
        applyFilmSettings()
    }

    /** Load a roll: film, length, push/pull for all images. */
    suspend fun loadRoll(film: String, output: String, length: Int, push: Double) {
        rollState.load(film, output, length, push)
        refreshRoll()
    }

    /** Rewind (also with a full roll): to the lab, develop. Full storage is logged; the roll then stays loaded. */
    suspend fun rewindRoll() {
        val r = roll ?: return
        try {
            rollState.rewind(r)
        } catch (e: java.io.IOException) {
            Log.w(TAG, "rewind roll ${r.id}", e)
            return
        }
        applyFilmSettings()
    }

    /** Discard roll: all images and the roll. */
    suspend fun discardRoll() {
        val r = roll ?: return
        rollState.discard(r)
        applyFilmSettings()
    }

    // --- Double exposure (docs/26) ----------------------------------------------------------------------------
    private val double = DoubleExposure(viewfinder) { effective.double }
    private val storedDouble: Int? get() = double.stored

    /** Number of exposures per image (2 or 3); null = off (always in simple mode). */
    val doubleCount: Int? get() = effective.double
    /** Weighting in EV: difference last − earlier exposure (−2 … +2); 0 = equally strong. */
    val doubleBalance: Float get() = double.balance
    /** Partial exposures of the current image already captured. */
    val doubleDone: Int get() = double.done

    /** Position of the ghost image in the viewfinder (screen, portrait; docs/26 §6); only with 2× and one earlier exposure. */
    val ghostPose: app.nlg.core.media.ExposurePose get() = double.ghostPose

    /** Gestures currently move and rotate the ghost image instead of focus and zoom. */
    var poseEditing: Boolean
        get() = double.poseEditing
        set(v) { double.poseEditing = v }

    /** Partial exposures in the viewfinder's ghost image (tests). */
    fun viewfinderExposureCount(): Int = viewfinder.exposureCount

    /** Changing the position is possible: 2× and the first exposure is available. */
    val poseAvailable: Boolean get() = double.poseAvailable

    fun changeGhostPose(p: app.nlg.core.media.ExposurePose) = double.changeGhostPose(p)

    /**
     * Choose mode (null = off). Switching off discards started partial exposures (confirmation in the UI), only
     * after running captures ([afterCaptures]).
     */
    suspend fun setDoubleMode(n: Int?) {
        if (n == null) afterCaptures {
            if (capture.pendingExposures > 0) clearDouble()
            double.choose(null)
            reselect()
        } else {
            double.choose(n)
            reselect()
        }
    }

    fun changeDoubleBalance(ev: Float) = double.changeBalance(ev)

    /** Discard started partial exposures; the mode stays on. Only after running captures ([afterCaptures]). */
    suspend fun discardDouble() = afterCaptures { clearDouble() }

    private suspend fun clearDouble() {
        withContext(Dispatchers.IO) { capture.discardExposures() }
        double.clear()
    }

    /**
     * [block] only when no capture is being taken or processed any more, in the controller's scope (if the
     * caller closes menu or bar, it still runs to the end). Otherwise discarding or "2× aus" (2× off) during the processing
     * of the last exposure would empty the partial exposures, the processing would deposit the new one as a hidden first one, and the
     * next photo would delete it: two exposures gone, the dialog named one (audit 2026-11-26). After processing
     * the image is finished, and there is nothing left to discard.
     */
    private suspend fun afterCaptures(block: suspend () -> Unit) {
        scope.launch {
            capture.inWork.first { it == 0 }
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.w(TAG, "after captures", t)
            }
        }.join()
    }

    /**
     * Open partial exposures belong to a multiple exposure block of the look ([lookModules], e.g. "doppel"), not to
     * the 2×/3× mode of the menu. Such a block also works in simple mode.
     */
    fun lookIsMulti(lookModules: List<String>): Boolean = storedDouble == null && lookModules.any(isMulti)

    /**
     * After start and capture: restore the started image, hold the film of the first exposure. [lookModules]: blocks of
     * the chosen look (null = those of the baked selection); with a multiple exposure block there the open image belongs
     * to the look and does not switch on the menu mode.
     */
    suspend fun refreshDouble(lookModules: List<String>? = null) {
        withContext(Dispatchers.IO) { capture.reloadPending() }  // the gallery may have created a first exposure (docs/26 §4)
        double.done = capture.pendingExposures
        val lookMulti = (lookModules ?: selection?.adjustments?.modules.orEmpty()).any(isMulti)
        if (double.done > 0 && double.stored == null && !lookMulti) double.stored = capture.pendingTotal.coerceIn(2, 3)
        double.applyBalance()
        double.applyGhostPose()
        val look = capture.pendingLook
        if (look != null && (selection?.film != look.first || selection?.output != look.second)) selectFilm(look.first, look.second)
        else if (doubleCount != null) reselect()
        // Ghost image missing (restart, gallery): develop from the first partial exposure
        val first = capture.firstPending
        if (look != null && first != null && viewfinder.exposureCount == 0) {
            runCatching {
                val (rgba, w, h) = withContext(Dispatchers.Default) { capture.service.ghostPreview(first, look.first, look.second) }
                viewfinder.setGhost(rgba, w, h)
            }.onFailure { Log.w(TAG, "ghost from ${first.name}", it) }
        }
    }

    /** Choose the current selection anew with the mode's block (controls stay). */
    private suspend fun reselect() {
        filmLock.withLock {
            // Read the selection only under the lock: a newer film that is just baking would otherwise be overwritten by the old one
            val sel = selection ?: return@withLock
            rebakeLocked(sel, sel.adjustments.withModule(null, isMulti))
        }
    }

    /** Rebake selection [sel] (light, blocks or preview anew); the controls stay. Only under [filmLock]. */
    private suspend fun rebakeLocked(sel: FilmSelection, adjustments: Adjustments = sel.adjustments) =
        selectFilmLocked(sel.film, sel.output, sel.cctK, sel.filters, sel.aging, sel.cross, adjustments, sel.userPreset,
            keepSettings = true)

    /** Block of the multiple exposure ([MULTI]). */
    private val isMulti: (String) -> Boolean = { filmLibrary.module(it)?.plugin == MULTI }

    // --- Bokeh in the viewfinder (docs/35 K6) ------------------------------------------------------------------------------
    private var storedBokeh by mutableStateOf<ViewfinderBokeh?>(null)

    /** Chosen bokeh; null = off (always in simple mode, the choice stays for Pro). */
    var bokeh: ViewfinderBokeh?
        get() = storedBokeh.takeIf {
            app.nlg.core.engine.EngineFeatures.BOKEH && uiMode == app.nlg.core.settings.UiMode.PRO
        }
        set(v) {
            storedBokeh = v
            applyBokeh()
        }

    // Depth estimation on its own thread "nlg-depth": for the bokeh and for the modules that read the depth of the scene
    private val depth = if (app.nlg.core.engine.EngineFeatures.BOKEH) ViewfinderDepth(context, scope, viewfinder,
        bokeh = { bokeh }, sceneDepth = { sceneDepth }, cameraInfo = { cameraInfo }, lens = ::bokehLens,
        focus = ::bokehFocus) else null

    /** A module that reads the depth of the scene is on in the current settings (ModuleDepth, e.g. haze). */
    @Volatile private var sceneDepth = false

    /** Bokeh to the engine: switch on or off, start or stop the depth estimation (also for the modules). */
    private fun applyBokeh() {
        if (!app.nlg.core.engine.EngineFeatures.BOKEH) return
        val depth = depth ?: return
        val camera = camera
        if (bokeh == null) viewfinder.setBokeh(null, null, 0, 0, 0.5f, 0.5f)
        if (!sceneDepth) viewfinder.setSceneDepth(null, 0, 0)
        if ((bokeh == null && !sceneDepth) || camera == null) {
            depth.stop()
            updateDetectRate()
            return
        }
        updateDetectRate()
        if (depth.running) return  // the loop gives the bokeh its lens with the next depth
        // Immediately on (still without depth, the image stays sharp): only then does the viewfinder draw images for the estimation
        cameraInfo?.let { info -> bokeh?.let { b -> bokehFocus(info).let { (fu, fv) -> viewfinder.setBokeh(bokehLens(b), null, 0, 0, fu, fv) } } }
        depth.start()
    }

    /** Depth for the modules after a change of the settings: start or stop the estimation (main thread). */
    private fun applySceneDepth(settings: Viewfinder.FilmSettings) {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            scope.launch(kotlinx.coroutines.Dispatchers.Main) { applySceneDepth(settings) }
            return
        }
        val wanted = app.nlg.core.presets.ModuleDepth.needed { settings[it] }
        if (wanted == sceneDepth) return
        sceneDepth = wanted
        applyBokeh()
    }

    /**
     * The lens values for the engine in the order of Viewfinder.setBokeh. Plus the orientation of the screen
     * relative to the upright photo: held in landscape, shapes with direction (strokes, ovals, crescents) and the
     * dividing line of the half lens in the viewfinder lie the way they will later be in the photo. The estimation loop calls this on every
     * new depth, so a rotation of the phone takes effect after at most one estimation.
     */
    private fun bokehLens(b: ViewfinderBokeh): FloatArray {
        val l = app.nlg.core.media.BokehLens.of(b.lens) ?: app.nlg.core.media.BokehLens.CLEAR
        // Rear camera: the upright photo is the screen, rotated clockwise by the hold; front camera counter-rotating
        val turn = if (cameraInfo?.facing == "front") (360 - deviceOrientation) % 360 else deviceOrientation
        val screen = when (turn) { 90 -> 6; 180 -> 3; 270 -> 8; else -> 1 }
        return l.viewfinderValues(b.fNumber, screen)
    }

    /** Focus of the bokeh in the camera buffer: tapped point, otherwise the autofocus face, otherwise the image center. */
    private fun bokehFocus(info: CameraCapabilities): Pair<Float, Float> {
        val p = focusPoint?.let { it.u to it.v } ?: autoPoint?.let { it.u to it.v } ?: (0.5f to 0.5f)
        return SensorMapping.of(info).point(p.first, p.second)
    }

    /** Images for the depth estimation of the bokeh and of the modules. */
    private fun updateDetectRate() {
        viewfinder.setDetectRate(if ((bokeh != null || sceneDepth) && camera != null) DEPTH_HZ else 0.0)
    }

    // --- Long exposure (docs/25) ---------------------------------------------------------------------------
    private var storedLong by mutableStateOf<LongPlan?>(null)

    /** Chosen long exposure; null = off (always in simple mode, the choice stays for Pro). */
    var longPlan: LongPlan?
        get() = effective.long
        set(v) { storedLong = v }

    /** Long exposure possible (fixed times and raw). */
    val longAvailable: Boolean get() = camera?.let { it.canBracket && it.canCaptureRaw } == true

    /** Phone rests calmly (tripod): for over 1 s hardly any rotation; then without alignment and with long times. */
    val steady: Boolean get() = motion.steady

    private fun updateHdr(now: Long) {
        val cam = camera ?: return
        hdr.update(now, cam, effective.hdr, motion.motion, nightOverride)
    }

    // --- Focus (docs/14 §4.1) --------------------------------------------------------------------------------
    enum class FocusState { SEARCHING, FOCUSED, FAILED }

    /**
     * Tapped point in the upright viewfinder image (0 … 1): the focus stands fixed there; [exposureLocked] also locks the
     * brightness (long press).
     */
    data class FocusPoint(val u: Float, val v: Float, val exposureLocked: Boolean)

    private val focusTracker = FocusTracker(scope, cameraSource = { camera }, infoSource = { cameraInfo },
        zoomSource = { zoom }, activity = { activity() })

    /** Chosen point (tap); null = image center, the camera focuses continuously (focus circle there, docs/18). */
    val focusPoint: FocusPoint? get() = focusTracker.focusPoint
    val focusState: FocusState get() = focusTracker.focusState

    /**
     * Lock focus on the point (u, v) of the viewfinder image (short tap); [lockExposure] also meters and locks the
     * brightness there (long press). Both apply until release ([clearFocus]) or until the next tap.
     */
    fun focusAt(u: Float, v: Float, lockExposure: Boolean) = focusTracker.focusAt(u, v, lockExposure)

    /** Release the lock or discard the focus point: continuous autofocus. */
    fun clearFocus() = focusTracker.clearFocus()

    /** Face currently being focused automatically (viewfinder coordinates); null = image center. */
    val autoPoint: ViewFace? get() = focusTracker.autoPoint

    /** Eye in the face [autoPoint] being focused on (docs/18 §7); null = face center. */
    val autoEye: ViewPoint? get() = focusTracker.autoEye

    /** Visible crop (format mask) in the viewfinder image; faces outside do not count. */
    var faceArea: ViewArea
        get() = focusTracker.faceArea
        set(v) { focusTracker.faceArea = v }

    /** Setting "Autofokus" (docs/18 §2.4): faces only in front (default), always or center only. */
    fun setAutoFocusMode(mode: AutoFocusMode) = focusTracker.setAutoFocusMode(mode)

    /**
     * For tests: faces as from the camera, in viewfinder coordinates (main thread). From the first call on, the
     * viewfinder ignores the camera's faces so that their reports (empty in the emulator) do not disturb the test.
     */
    fun injectFaces(faces: List<ViewFace>) = focusTracker.injectFaces(faces)

    @Volatile var lastError: String? = null
        private set

    /**
     * Camera could not be started or was lost, and the automatic retry failed too: hint in the
     * viewfinder. null = running (or retry pending).
     */
    var cameraError: String? by mutableStateOf(null)
        private set
    /** Automatic retry after a failure already used up; free again with a new surface or camera switch. */
    private var retried = false

    /**
     * Films, outputs and preset packs; the engine bakes the preview on the device (docs/12 §5). The same instance as
     * in development ([app.nlg.core.media.DevelopService], also [capture]).
     */
    val filmLibrary: FilmLibrary = app.nlg.core.media.DevelopService.get(context).library

    // --- Quality, frame rate, thermals -----------------------------------------------------------------------
    private val quality = QualityControl(context).also { viewfinder.setHqPreview(it.hqPreview) }  // engine default is on, app default off
    private var userSettings: Viewfinder.FilmSettings? = null
    private var regulation: Job? = null

    /** Current quality tier (for display and tests), by the setting "Live-Vorschau" (live preview) (09 §4.1). */
    val tier: QualityTier get() = quality.tier

    /** Live preview (09 §4.1): quality tier or off (neutral viewfinder image, film only in the photo). */
    val previewMode: PreviewMode get() = quality.previewMode

    fun setPreviewMode(mode: PreviewMode) {
        if (mode == previewMode) return
        val wasOff = previewMode == PreviewMode.OFF
        quality.previewMode = mode
        applyFilmSettings()
        applySurfaceScale()
        if (mode == PreviewMode.OFF) scope.launch(Dispatchers.Default) { runCatching { viewfinder.clearFilm() } }
        else if (wasOff && selection != null) scope.launch {  // film back into the viewfinder
            runCatching {
                filmLock.withLock {
                    // Read only here, not before the lock (see reselect)
                    selection?.let { rebakeLocked(it) }
                }
            }
        }
    }

    /** HQ preview in the viewfinder (09 §4.1): switch of the settings; off takes precedence over [previewMode] and the regulation. */
    val hqPreview: Boolean get() = quality.hqPreview

    fun setHqPreview(on: Boolean) {
        if (on == quality.hqPreview) return
        quality.hqPreview = on
        viewfinder.setHqPreview(on)
        applyFilmSettings()
    }

    /** Format of the photo: reference of the vignette in the viewfinder (corner of the format as in the photo). */
    fun setFrameAspect(aspect: app.nlg.core.settings.Aspect) {
        frameAspect = aspect
        applyFrame()
    }
    private var frameAspect: app.nlg.core.settings.Aspect? = null

    /** The photo is the strip of the photo booth ([PhotoFrame.STRIP]); the chosen format has no effect meanwhile. */
    var strip by mutableStateOf(false)
        private set

    private fun applyFrame() {
        val aspect = frameAspect ?: return
        val s = effectiveSettings()
        val multi = doubleCount != null || selection?.adjustments?.modules.orEmpty().any(isMulti)
        val frame = PhotoFrame.of(aspect, multi) { s?.get(it) }
        strip = frame.isStrip
        viewfinder.setFrameAspect(frame.ratio)
    }
    val targetFps: Int get() = quality.fps

    private var currentFilm: String? = null
    private var selection: FilmSelection? = null

    /** Effect recipe of the current look (docs/51 §2.2); [FilmState] sets it, a capture takes it along. */
    var effects by mutableStateOf<EffectLabel?>(null)

    /** Film currently baked in the viewfinder (for tests and displays); null = without film. */
    val selectedFilm: String? get() = selection?.film

    /** Look currently baked in the viewfinder (for tests); null = without film. */
    val selectedLook: LookSpec? get() = selection?.look

    // --- Scene light from the camera's white balance (docs/12 §9) ---------------------------------------------
    private val light = LightFollower(scope, selection = { selection }, lastPanMs = { motion.lastPanMs },
        rebake = { sel ->
            filmLock.withLock {
                if (selection != sel || sel == null) return@withLock false
                rebakeLocked(sel)  // sel.cctK is null here (auto)
                true
            }
        },
        afterRebake = { prebake(lastPrebake) })
    /** Estimated scene light in K (smoothed), null until the first estimate or without color matrices. */
    val sceneCct: Double? get() = light.sceneCct
    /** Color temperature with which the current film preview is baked. */
    val bakedCct: Double? get() = light.bakedCct
    // Remembers the looks last requested for pre-baking (neighbors in the carousel)
    @Volatile private var lastPrebake: List<FilmSelection> = emptyList()
    /** First baking ran without a light measurement (camera estimate did not arrive within 800 ms). */
    val bakedWithoutLight: Boolean get() = light.bakedWithoutLight

    /** Size of the viewfinder stream (sensor orientation), for the aspect ratio of the viewfinder surface. */
    val previewSize: app.nlg.core.camera.PixelSize
        get() = cameraInfo?.let { TierClassifier.previewSize(it) } ?: app.nlg.core.camera.PixelSize(1280, 960)

    /** Roll angle of the device at release (horizon, 09 §4.3); null without sensor. */
    @Volatile var rollProvider: () -> Float? = { null }

    /** Raw ring buffer runs (tier A) and how many frames it holds. */
    val burstActive: Boolean get() = camera?.zslActive == true
    val burstFill: Int get() = camera?.zslFill ?: 0

    /** Capture and development (docs/12 M3). */
    val capture = Capture(context, secureSince)

    /**
     * Whether shutter releases may be queued during a capture: only for independent single photos. Long exposure,
     * multiple exposure and film roll build on the previous capture and run one after the other.
     */
    val canQueueShots: Boolean
        get() = roll == null && doubleCount == null && (longPlan == null || !longAvailable) &&
            capture.pendingExposures == 0 &&
            selection?.adjustments?.modules.orEmpty().none(isMulti)

    /**
     * Capture a photo and develop it in the background; returns the URI of the JPEG. Without a chosen film the
     * app develops with the default film. The scene light comes from the capture unless it is fixed in the viewfinder.
     */
    suspend fun takePhoto(): android.net.Uri? {
        // Roll, multiple exposure, long exposure: the next release only after this one (the roll counter is refreshed at the end)
        if (canQueueShots) return takePhotoNow()
        check(!inFlight) { "capture in progress" }
        inFlight = true
        try {
            return takePhotoNow()
        } finally {
            inFlight = false
        }
    }

    /** A capture that cannot be queued is running ([takePhoto]); the shutter waits for it. */
    var inFlight by mutableStateOf(false)
        private set

    private suspend fun takePhotoNow(): android.net.Uri? {
        activity()
        val cam = camera ?: throw IllegalStateException("camera not running")
        startJob?.join()  // cam.start() opens asynchronously; before that the camera delivers no raw yet
        check(camera === cam) { "camera changed while starting" }
        val info = cameraInfo ?: throw IllegalStateException("no camera")
        val chosen = selection ?: plainLook(filmLibrary.defaultFilm)
        // Double exposure (docs/26): block of the mode safely on the selection, even if the film came only afterwards
        val sel = double.module()?.takeIf { it !in chosen.adjustments.modules }?.let { m ->
            chosen.copy(look = chosen.look.copy(adjustments = chosen.adjustments.withModule(m, isMulti)))
        } ?: chosen
        // Multiple exposure (docs/13 §4.1): partial exposures as ghost image in the viewfinder, the last one develops all
        val total = doubleCount ?: sel.adjustments.modules.mapNotNull { filmLibrary.module(it) }
            .firstOrNull { it.plugin == MULTI }?.exposures ?: 1
        if (total <= 1 && capture.pendingExposures > 0) {
            withContext(Dispatchers.IO) { capture.discardExposures() }
            viewfinder.clearExposures()
        }
        val focus = focusPoint?.let { RecipeFocus(it.u.toDouble(), it.v.toDouble(), it.exposureLocked, RecipeFocus.TAP) }
            ?: autoEye?.let { RecipeFocus(it.u.toDouble(), it.v.toDouble(), false, RecipeFocus.EYE) }
            ?: autoPoint?.let { RecipeFocus(it.u.toDouble(), it.v.toDouble(), false, RecipeFocus.FACE) }
            ?: RecipeFocus(0.5, 0.5, false, RecipeFocus.CENTER)
        val r = roll
        check(r == null || !r.full) { "roll is full" }
        val long = longPlan?.takeIf { longAvailable }?.copy(tripod = steady)
        val settingsNow = effectiveSettings().takeIf { selection != null }
        val shown = settingsNow?.let { s -> shownEffects(Look.of(sel), s, filmDefaults ?: s, effects) }
        val burst = BurstPlan.of(settingsNow).takeIf { long == null && total <= 1 && capture.pendingExposures == 0 }
        // Hold the ghost image right after the camera phase: shows the captured subject, not the camera that has meanwhile been panned
        var ghost = false
        val uri = try {
            capture.takeAndDevelop(cam, info, sel.copy(effects = shown), settingsNow, rollProvider(), total,
                focus, hdrPlan, hdrEvApplied, deviceOrientation, face = focusTracker.faceForMetering(info), viewMeter = viewfinder.meter,
                filmRoll = r?.id, long = long, multiEv = double.evs(),
                multiPose = double.poseForRecipe(cameraInfo, zoom, cameraRunning = camera != null),
                bokeh = bokeh?.let { app.nlg.core.media.RecipeBokeh(it.lens, it.fNumber, focus.x, focus.y) },
                burst = burst,
                onCaptured = {
                    if (total > 1 && capture.pendingExposures + 1 < total) {
                        viewfinder.captureExposure()
                        ghost = true
                    }
                })
        } catch (t: Throwable) {
            if (ghost && t !is kotlinx.coroutines.CancellationException) viewfinder.clearExposures()  // capture failed (not a cancellation): discard ghost images
            throw t
        }
        double.done = capture.pendingExposures
        if (sel !== chosen) reselect()  // viewfinder gets the block afterwards (ghost image)
        if (double.done == 0) {  // image finished: position back
            double.resetPose()
            double.poseEditing = false
        }
        double.applyGhostPose()
        if (r != null) refreshRoll()
        // Ghost image as long as partial exposures are open (also in a roll, docs/26 §3)
        if (capture.pendingExposures == 0) viewfinder.clearExposures() else if (!ghost) viewfinder.captureExposure()
        return uri
    }

    private val filmLock = Mutex()  // baking one after another: the last choice lands last

    /**
     * Choose a film (null = without film), with output (null = film default), scene light in K (null = tuning
     * of the film), attachment filters and aging (short names from the pack) and cross processing (output then from
     * [FilmLibrary.Film.crossOutputs]). If the film stays the same, exposure, push, contrast and grain keep their values; values of the output
     * (brightness, filtration, highlights) are new. Returns the values for the controls.
     */
    suspend fun selectFilm(id: String?, output: String? = null, cctK: Double? = null, filters: List<String> = emptyList(),
                           aging: String? = null, cross: Boolean = false,
                           adjustments: Adjustments = Adjustments()): Viewfinder.FilmSettings? =
        filmLock.withLock { selectFilmLocked(id, output, cctK, filters, aging, cross, adjustments, null) }

    /** Choose an own preset (docs/01 §2): look, adjustments and controls as saved. */
    suspend fun selectUserPreset(p: UserPreset): Viewfinder.FilmSettings? = filmLock.withLock {
        val defaults = selectFilmLocked(p.film, p.output, p.cctK, p.filters, p.aging, p.cross, p.adjustments, p.id)
        val own = p.settings.takeIf { it.isNotEmpty() }?.let(RecipeSettings::fromNamed) ?: return@withLock defaults
        userSettings = own
        applyFilmSettings()
        own
    }

    private suspend fun selectFilmLocked(id: String?, output: String?, cctK: Double?, filters: List<String>,
                                         aging: String?, cross: Boolean, given: Adjustments,
                                         userPreset: String?, keepSettings: Boolean = false): Viewfinder.FilmSettings? {
        activity()
        // Double exposure (docs/26): block stays with every film choice as long as the mode is on
        val adjustments = if (doubleCount != null) given.withModule(double.module(), isMulti)
            else given
        if (id == null) {
            withContext(Dispatchers.Default) { viewfinder.clearFilm() }
            userSettings = null
            currentFilm = null
            selection = null
            applyFrame()
            return null
        }
        val film = filmLibrary.film(id)
        val out = output ?: if (cross) film.crossOutputs.first() else film.defaultOutput
        val dir = withContext(Dispatchers.IO) { filmLibrary.prepare(id, out, adjustments.groups.values) }
        packDir = dir.absolutePath
        // First choice at start: wait for the first light measurement (at most 800 ms)
        light.awaitFirstLight(fixedCct = cctK != null, cameraRunning = camera != null)
        val bake = bakeCct(film, cctK)
        // If exactly this look is being pre-baked right now, the engine waits for it instead of baking a second time
        withContext(Dispatchers.Default) {
            val ready = viewfinder.isPrebaked(dir.absolutePath, id, out, bake, filters = filters, aging = aging, cross = cross,
                adjust = adjustments.engineJson())
            val t0 = SystemClock.elapsedRealtime()
            viewfinder.setFilmFromPack(dir.absolutePath, id, out, bake, filters = filters, aging = aging,
                cross = cross, adjust = adjustments.engineJson())
            Log.d(TAG, "Film $id/$out ${bake.toInt()} K: ${SystemClock.elapsedRealtime() - t0} ms" +
                if (ready) " (vorgebacken)" else "")
            Log.i(TAG, "Backen $id/$out ${bake.toInt()} K, Szene ${sceneCct?.toInt() ?: "–"} K, Kamera ${camera != null}, " +
                "vorgebacken $ready, Regler behalten $keepSettings")
        }
        light.baked(bake, fixedCct = cctK != null)
        if (previewMode == PreviewMode.OFF) withContext(Dispatchers.Default) { viewfinder.clearFilm() }
        if (keepSettings && userSettings != null && currentFilm == id) {  // only light or blocks are new
            selection = FilmSelection(id, out, cctK, filters, aging, cross, adjustments, userPreset)
            applyFilmSettings()
            return userSettings
        }
        val defaults = viewfinder.filmSettings()
        filmDefaults = defaults
        val previous = userSettings.takeIf { currentFilm == id }
        val settings = previous?.let {
            defaults.copy(ev = it.ev, push = it.push, contrast = it.contrast, grain = it.grain,
                halation = it.halation, adjacency = it.adjacency)
        } ?: defaults
        currentFilm = id
        selection = FilmSelection(id, out, cctK, filters, aging, cross, adjustments, userPreset)
        userSettings = settings
        applyFilmSettings()
        return settings
    }

    /** Light for baking: fixed if chosen, otherwise the estimate from the camera's white balance, until then the film's tuning. */
    private fun bakeCct(film: FilmLibrary.Film, cctK: Double?): Double = cctK ?: sceneCct ?: film.balanceCctK

    // --- Pre-baking for the preset carousel (docs/17 §4.3) ----------------------------------------------------
    /** Folder of the unpacked pack (the same for all films), known after the first baking. */
    @Volatile private var packDir: String? = null
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val prebakeDispatcher = Dispatchers.Default.limitedParallelism(1)
    private var prebakeJob: Job? = null

    /** Look of the pure film with default output; the preset bar adds the effects ([FilmState.barLook]). */
    fun plainLook(filmId: String): FilmSelection =
        filmLibrary.film(filmId).let { FilmSelection(it.id, it.defaultOutput, null, emptyList(), null, false) }

    /** Look of an own preset. */
    fun presetLook(p: UserPreset): FilmSelection =
        FilmSelection(p.look, p.id)

    /** Whether the viewfinder can use this look without baking (light in steps of 10 mired). */
    fun isPrebaked(look: FilmSelection): Boolean {
        val dir = packDir ?: return false
        val film = runCatching { filmLibrary.film(look.film) }.getOrNull() ?: return false
        return viewfinder.isPrebaked(dir, look.film, look.output, bakeCct(film, look.cctK), filters = look.filters,
            aging = look.aging, cross = look.cross, adjust = look.adjustments.engineJson())
    }

    /**
     * Pre-bake looks in the background, in this order (the nearest first); a new call replaces the
     * previous one. Runs next to the real baking on its own thread. Nothing with "Live-Vorschau: Aus" (live preview: off) and strong
     * warming, with "Sparsam" (economical) only the first two (docs/17 §4.3).
     */
    fun prebake(looks: List<FilmSelection>) {
        lastPrebake = looks
        prebakeJob?.cancel()
        val limit = when {
            previewMode == PreviewMode.OFF || quality.thermal == QualityGovernor.Thermal.SEVERE -> 0
            previewMode == PreviewMode.SAVER -> 2
            else -> looks.size
        }
        val todo = looks.take(limit)
        if (todo.isEmpty()) return
        prebakeJob = scope.launch(prebakeDispatcher) {
            for (look in todo) {
                ensureActive()
                if (isPrebaked(look)) {
                    Log.d(TAG, "Vorgebacken ${look.film}/${look.output}: liegt bereit")
                    continue
                }
                runCatching {
                    val film = filmLibrary.film(look.film)
                    val dir = filmLibrary.prepare(look.film, look.output, look.adjustments.groups.values).absolutePath
                    packDir = dir
                    val cct = bakeCct(film, look.cctK)
                    val adjust = look.adjustments.engineJson()
                    val t0 = SystemClock.elapsedRealtime()
                    viewfinder.prebakeFromPack(dir, look.film, look.output, cct, filters = look.filters,
                        aging = look.aging, cross = look.cross, adjust = adjust)
                    Log.d(TAG, "Vorgebacken ${look.film}/${look.output} ${cct.toInt()} K: ${SystemClock.elapsedRealtime() - t0} ms")
                }.onFailure { Log.w(TAG, "prebake ${look.film} failed", it) }
            }
        }
    }

    /** Values of the chosen film without changes (marks of the controls and "Zurücksetzen" (reset) in the factory). */
    @Volatile var filmDefaults: Viewfinder.FilmSettings? = null
        private set

    fun setFilmSettings(settings: Viewfinder.FilmSettings) {
        activity()
        userSettings = settings
        applyFilmSettings()
    }

    /** User interaction (touch, controls): viewfinder at full frame rate again. */
    fun activity() = quality.activity(SystemClock.elapsedRealtime())

    // --- Quick access (09 §4.4): color temperature as lab filtration -----------------------------------------
    /**
     * Color temperature shift in mired (+ = warmer) of the warmth control in the viewfinder; takes effect in addition to the preset's
     * warmth (which stays unchanged) as filtration for scan and slide or printing light, also for the photo.
     */
    private val temperatureState = androidx.compose.runtime.mutableFloatStateOf(0f)
    val temperatureMired: Float get() = temperatureState.floatValue

    fun setTemperatureMired(m: Float) {
        temperatureState.floatValue = m
        activity()
        applyFilmSettings()
    }

    /**
     * Controls including color temperature according to the Planckian radiator ([app.nlg.core.lookui.Warmth.shift]): red and
     * blue opposite, green stays; for scan as filtration, for print as printing light. Paper (black and white) stays.
     */
    fun effectiveSettings(): Viewfinder.FilmSettings? {
        val s = (userSettings ?: return null).let { u -> roll?.let { u.copy(push = it.push.toFloat()) } ?: u }  // roll: push for all
        val m = temperatureMired
        if (m == 0f) return s
        val kind = filmLibrary.outputKind(selection?.output)
        return app.nlg.core.lookui.Warmth.shift(s, kind, m)  // B/W paper: unchanged
    }

    private fun applyFilmSettings() {
        applyFrame()
        val s = effectiveSettings() ?: return
        val e = quality.effects
        // HDR M1: the camera exposes less; the viewfinder's own exposure already compensates for this via time × ISO
        // (docs/16 §3.2, docs/22 §6), therefore no surcharge here anymore.
        viewfinder.setFilmSettings(s.copy(halation = s.halation * e.halation,
            adjacency = s.adjacency * e.adjacency))
        applySceneDepth(s)
    }

    private fun applySurfaceScale() {
        val h = holder ?: return
        val scale = quality.effects.surfaceScale
        if (scale >= 1f) {
            if (fixedSize) h.setSizeFromLayout()
            fixedSize = false
        } else if (naturalWidth > 0) {
            fixedSize = true
            h.setFixedSize((naturalWidth * scale).toInt(), (naturalHeight * scale).toInt())
        }
    }

    // --- Hold of the phone (orientation of the photo) ---------------------------------------------------------
    /** Hold, rounded to 90° ([DeviceOrientation]); the app stays portrait, the photo follows the hold. */
    @Volatile var deviceOrientation = 0
        private set

    private val orientationListener = object : android.view.OrientationEventListener(context) {
        override fun onOrientationChanged(degrees: Int) {
            if (degrees == ORIENTATION_UNKNOWN) return  // lying flat: keep the last hold
            val snapped = DeviceOrientation.snap(degrees, deviceOrientation)
            if (snapped == deviceOrientation) return
            deviceOrientation = snapped
            pushOrientation()
        }
    }

    /**
     * Some modules (haze, light rays, the shift of the distortion) need the up direction of the photo: the film pass runs on the camera image in sensor
     * orientation, so it gets the EXIF orientation the photo would have with the current hold (as in [Capture]).
     */
    private fun pushOrientation() {
        val info = cameraInfo ?: return
        val exif = DeviceOrientation.exif(info, deviceOrientation).toFloat()
        for (m in ModuleInputs.ORIENTATION_MODULES)
            runCatching { viewfinder.setModuleInputs(m, "orientation", floatArrayOf(exif)) }
                .onFailure { Log.w(TAG, "$m orientation: ${it.message}") }
    }

    private fun startRegulation() {
        if (regulation?.isActive == true) return
        quality.listenThermal()
        regulation = scope.launch {
            while (isActive) {
                delay(TICK_MS)
                val now = SystemClock.elapsedRealtime()
                quality.nextFps(now)?.let { fps ->
                    camera?.setFrameRate(fps)
                    voteFrameRate(fps)
                    quality.updateHintTarget()
                }
                updateHdr(now)
                motion.updateSteady(now)
                val stats = runCatching { viewfinder.stats() }.getOrNull() ?: continue
                if (quality.evaluate(now, stats)) {
                    applyFilmSettings()
                    applySurfaceScale()
                }
            }
        }
    }

    // --- Surface and camera ----------------------------------------------------------------------------------
    override fun surfaceCreated(holder: SurfaceHolder) {
        this.holder = holder
        retried = false  // back in the app: an automatic retry again
        if (cameraInfo == null) {
            lastError = context.getString(R.string.viewfinder_error_no_camera)
            return
        }
        runCatching { viewfinder.attach(holder.surface) }.onFailure {
            lastError = it.message
            return
        }
        voteFrameRate(quality.fps)
        startCamera(holder)
    }

    /** Tells the display the content rate, so that an LTPO panel can run at 30 or 15 Hz (docs/32 §4.1, VF-06). */
    private fun voteFrameRate(fps: Int) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val surface = holder?.surface ?: return
        runCatching { surface.setFrameRate(fps.toFloat(), Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE) }
            .onFailure { Log.w(TAG, "frame rate vote: ${it.message}") }
    }

    /** Open the camera and start the stream on the (already connected) surface. */
    private fun startCamera(holder: SurfaceHolder) {
        val info = cameraInfo ?: return
        cameraError = null
        // New session: the camera settles anew (estimate the light anew, track the baked film immediately)
        light.newSession()
        // The app is fixed in portrait: device rotation 0
        val mapping = SensorMapping.of(info)
        viewfinder.setOrientation(mapping.rotation, mirror = mapping.mirror)
        pushOrientation()
        lateinit var cam: ViewfinderCamera
        var seenDropped = -1L
        var seenRequests = -1L
        // Camera disconnected or in use (CameraAccessException): report the error instead of crashing
        cam = runCatching { ViewfinderCamera(context, info, onFrame = onFrame@{ buffer, timestamp ->
            if (camera !== cam) return@onFrame  // closing camera: its last frames would use the new orientation
            val t0 = System.nanoTime()
            // Diagnostics (docs/38 §13): only on change to the engine
            val dropped = cam.previewDropped
            val requests = cam.requestChanges
            if (dropped != seenDropped || requests != seenRequests) {
                seenDropped = dropped
                seenRequests = requests
                viewfinder.noteCamera(dropped, requests)
            }
            viewfinder.frame(buffer, timestamp)?.let { e ->
                lastError = e
                if (e == Viewfinder.DEVICE_LOST && !recovering) {
                    recovering = true
                    scope.launch { recoverDevice() }
                }
            }
            val tid = cam.threadId
            if (quality.hintThreads.request(tid)) {
                scope.launch { if (camera === cam) quality.startHints(tid) }  // not for an already ended camera
            }
            quality.reportWork(System.nanoTime() - t0)
        }, onNeutral = { neutral, settled -> if (camera === cam) light.update(cam, neutral, settled) }, zslFrames = burstFrames(info),
            onFocusState = focusTracker::onAfState, onFaces = { faces -> focusTracker.onFaces(cam, faces) }) }
            .getOrElse {
                lastError = it.message ?: it.javaClass.simpleName
                cameraError = lastError
                Log.w(TAG, "camera open failed", it)
                return
            }
        cam.setZoom(zoom)
        cam.setFaceDetect(focusTracker.faceDetectWanted)
        // Exposure per frame (docs/22 §6): the viewfinder converts the HDR underexposure of the camera's automatic back
        cam.onExposure = { ts, e, comp -> if (camera === cam) viewfinder.setFrameExposure(ts, e, comp) }
        cam.onLost = { why -> scope.launch { cameraFailed(cam, why) } }  // camera thread → Main
        viewfinder.calibReset()
        // A closing camera keeps reporting until its close ends: only the current camera feeds light, exposure and calibration
        cam.onCalibRaw = { ts, grid, w, h, t, neutral ->
            if (camera === cam) viewfinder.calibRaw(ts, grid, w, h, t.cm1, t.cm2, t.cc1, t.cc2, t.illuminant1, t.illuminant2, neutral)
        }
        hdr.resetEv()
        motion.start()
        camera = cam
        applyBokeh()  // bokeh in the viewfinder (docs/35 K6)
        light.start()
        capture.location.warmUp(settingsRepo.current.location)
        val previous = closing
        startJob = scope.launch {
            runCatching {
                if (previous != null) withContext(Dispatchers.IO) { previous.get() }  // camera device free again
                cam.start()
            }.onFailure {
                lastError = it.message
                Log.w(TAG, "camera start failed", it)
                if (it !is kotlinx.coroutines.CancellationException) cameraFailed(cam, it.message ?: it.javaClass.simpleName)
            }
        }
        activity()
        startRegulation()
        if (orientationListener.canDetectOrientation()) orientationListener.enable()  // only while the camera runs
        ViewfinderDiagnostics.active = this
    }

    /**
     * Camera could not be started or was lost (Main): clean up and reopen once after a short pause;
     * if that fails too, hint in the viewfinder ([cameraError]). Without this path the viewfinder stayed silently black or
     * frozen. Running captures end as when leaving the app (close() waits for them).
     */
    private fun cameraFailed(cam: ViewfinderCamera, why: String) {
        if (camera !== cam) return  // already replaced or closed (start error and onLost may both come)
        lastError = why
        Log.w(TAG, "camera lost: $why")
        stopCamera()
        val h = holder ?: return
        if (retried) {
            cameraError = why
            cameraInfo?.let { waitForCamera(it.id) }
            return
        }
        retried = true
        scope.launch {
            delay(RETRY_MS)  // another app or the camera service release the device
            // Only if meanwhile nobody else has opened (surface new, camera switch): no double opening
            if (camera == null && this@ViewfinderController.holder === h) startCamera(h)
        }
    }

    @Volatile private var recovering = false
    private val deviceRetry = DeviceLostRetry()

    /**
     * Lost Vulkan device (docs/49 VF-02): the GPU driver was reset, the viewfinder stays black until it gets a new
     * device. New native viewfinder, then the same steps as at start (surface, camera, film). At most once per
     * [DeviceLostRetry.INTERVAL_MS].
     */
    private suspend fun recoverDevice() {
        try {
            delay(deviceRetry.reserve(SystemClock.elapsedRealtime()))
            val h = holder ?: return  // surface gone: surfaceCreated starts anew
            Log.w(TAG, "Vulkan device lost: new viewfinder")
            stopCamera()
            awaitCameraClosed()
            runCatching { viewfinder.recreate() }.onFailure {
                lastError = it.message
                return
            }
            viewfinder.setHqPreview(quality.hqPreview)
            applyFrame()
            surfaceCreated(h)  // attach, camera, orientation, bokeh
            try {
                filmLock.withLock { selection?.let { rebakeLocked(it) } }
                double.applyGhostPose()
            } catch (e: IllegalStateException) {  // device lost again: the next frame reports it, the next retry follows
                lastError = e.message
            }
        } finally {
            recovering = false
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (!fixedSize) {  // remember natural size as long as not reduced
            naturalWidth = width
            naturalHeight = height
            // A reduced tier set before the size was known (e.g. "battery saver" at start) takes effect now (VF-01)
            if (quality.effects.surfaceScale < 1f) applySurfaceScale()
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        stopCamera()
        awaitCameraClosed()  // no camera frame may reach the viewfinder after detach
        viewfinder.detach()
        this.holder = null
    }

    fun stats(): Viewfinder.Stats = viewfinder.stats()

    init {
        // Mode (docs/34 §2.3): one source, whether switched from the menu or the settings. Only after
        // all fields are built (Dispatchers.Main does not start immediately); the first value is the one already set.
        scope.launch {
            settingsRepo.uiMode.collect {
                try {
                    setUiMode(it)
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    Log.w(TAG, "mode $it", t)
                }
            }
        }
    }

    /** Small image of the viewfinder as it currently looks (preview of own presets, docs/15 §4); null without surface. */
    suspend fun snapshotBitmap(maxSide: Int = 320): android.graphics.Bitmap? {
        val h = holder ?: return null
        if (naturalWidth <= 0 || naturalHeight <= 0) return null
        val scale = maxSide.toFloat() / maxOf(naturalWidth, naturalHeight)
        val bmp = android.graphics.Bitmap.createBitmap(maxOf(1, (naturalWidth * scale).toInt()), maxOf(1, (naturalHeight * scale).toInt()),
            android.graphics.Bitmap.Config.ARGB_8888)
        return kotlinx.coroutines.suspendCancellableCoroutine { cont ->
            runCatching {
                android.view.PixelCopy.request(h.surface, bmp, { result ->
                    cont.resumeWith(Result.success(bmp.takeIf { result == android.view.PixelCopy.SUCCESS }))
                }, android.os.Handler(android.os.Looper.getMainLooper()))
            }.onFailure { if (cont.isActive) cont.resumeWith(Result.success(null)) }
        }
    }

    fun release() {
        stopCamera()
        awaitCameraClosed()
        cameraCloser.shutdown()
        // Detach and close wait for running bakes and the GPU (up to over 1 s): not on the main thread. Calls after
        // close are ignored by the viewfinder.
        val vf = viewfinder
        Thread({
            runCatching {
                vf.detach()
                vf.close()
            }.onFailure { Log.w(TAG, "release viewfinder", it) }
        }, "nlg-viewfinder-release").start()
        quality.release()
        orientationListener.disable()
        scope.cancel()
        depth?.release()
        if (ViewfinderDiagnostics.active === this) ViewfinderDiagnostics.active = null
    }

    private val cameraManager = context.getSystemService(android.hardware.camera2.CameraManager::class.java)
    private var availability: android.hardware.camera2.CameraManager.AvailabilityCallback? = null

    /**
     * Waits, after the retry in [cameraFailed] has failed too, until camera [id] becomes available again,
     * and then restarts the viewfinder. Runs only as long as the error and the surface exist; [stopCamera] unsubscribes.
     */
    private fun waitForCamera(id: String) {
        if (availability != null) return
        val callback = object : android.hardware.camera2.CameraManager.AvailabilityCallback() {
            // On registering, Android immediately reports the current state; restart only after "unavailable" →
            // "available". Shorter than RETRY_MS in use was mostly just the own device, just closed.
            private var unavailableAt = -1L
            override fun onCameraUnavailable(cameraId: String) {
                if (cameraId == id) unavailableAt = SystemClock.elapsedRealtime()
            }
            override fun onCameraAvailable(cameraId: String) {
                if (cameraId != id || unavailableAt < 0) return
                if (SystemClock.elapsedRealtime() - unavailableAt < RETRY_MS) return
                val h = holder ?: return
                stopCamera()
                startCamera(h)
            }
        }
        availability = callback
        cameraManager.registerAvailabilityCallback(callback, android.os.Handler(android.os.Looper.getMainLooper()))
    }

    private fun stopWaitingForCamera() {
        availability?.let { cameraManager.unregisterAvailabilityCallback(it) }
        availability = null
    }

    private fun stopCamera() {
        stopWaitingForCamera()
        capture.location.cancelWarmUp()
        orientationListener.disable()
        depth?.stop()  // bokeh: depth estimation rests until the camera runs again
        prebakeJob?.cancel()
        runCatching { viewfinder.clearPrebaked() }  // do not hold memory in the background
        motion.stop()
        focusTracker.resetOnStop()
        light.stop()
        regulation?.cancel()  // do not let the regulation loop (0.5 s) continue without a camera; startCamera restarts it
        startJob?.cancel()
        // After release the closer is shut down: close right here
        camera?.let { c -> closing = runCatching { cameraCloser.submit { c.close() } }.getOrElse { c.close(); null } }
        camera = null
        quality.stopHints()  // ADPF session belongs to the threads of this camera
    }

    /**
     * Frames in the raw ring buffer (docs/04 §6): on tier A (raw series ≥ 10 fps) [BURST_FRAMES], otherwise 0 (single image
     * with shutter). [burstOverride] sets the number for tests and device measurements.
     */
    private fun burstFrames(info: CameraCapabilities): Int =
        burstOverride ?: if (TierClassifier.classify(info) == Tier.A) BURST_FRAMES else 0

    companion object {
        /** For tests: size of the ring buffer independent of the device class (null = by tier). */
        @Volatile var burstOverride: Int? = null
        /** Night weight for tests and device measurements (by day check the long series at night); null = measured. */
        @Volatile var nightOverride: Double? = null
        const val BURST_FRAMES = 6
        private const val TAG = "nlg.viewfinder"
        private const val TICK_MS = 500L
        /** Pause before the automatic retry after a camera failure. */
        private const val RETRY_MS = 1_000L
        /** Upper limit of depth estimations per second in the viewfinder; actually the model determines the pace (CPU about 550 ms per estimation). */
        private const val DEPTH_HZ = 10.0
        private const val MULTI = "multi-exposure"
    }
}

/** Access for tests and the status display: the currently running viewfinder. */
object ViewfinderDiagnostics {
    @Volatile var active: ViewfinderController? = null
}
