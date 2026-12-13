package app.nlg.feature.viewfinder

import android.content.Context
import android.net.Uri
import app.nlg.core.camera.CameraCapabilities
import app.nlg.core.camera.DeviceOrientation
import app.nlg.core.camera.ViewfinderCamera
import app.nlg.core.engine.Developer
import app.nlg.core.engine.Viewfinder
import app.nlg.core.engine.get
import app.nlg.core.media.DevelopService
import app.nlg.core.media.RollService
import app.nlg.core.media.Recipe
import app.nlg.core.media.RecipeFile
import app.nlg.core.media.RecipeFocus
import app.nlg.core.media.RecipeZoom
import app.nlg.core.camera.ZoomStops
import app.nlg.core.camera.HdrMethod
import app.nlg.core.camera.HdrPlan
import app.nlg.core.media.RecipeHdr
import app.nlg.core.media.RecipeLong
import app.nlg.core.media.RecipeExposure
import app.nlg.core.media.PendingExposures
import android.util.Log
import app.nlg.core.engine.RecipeSettings
import app.nlg.core.presets.Adjustments
import app.nlg.core.presets.EffectLabel
import app.nlg.core.presets.LookFields
import app.nlg.core.presets.LookSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import app.nlg.core.settings.AppSettings
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Mutex
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/** Choice in the viewfinder that a capture takes along (recipe, docs/04 §5): core fields of the look and own preset. */
data class FilmSelection(
    /** Scene light null = measured from the capture during development. */
    override val look: LookSpec,
    /** Own preset the choice comes from. */
    val userPreset: String? = null,
    /** Effect recipe of the look at the release; only for the capture, not set in the baked choice. */
    val effects: EffectLabel? = null,
) : LookFields by look {
    /** Choice from individual fields as before [LookSpec] (same order and defaults). */
    constructor(
        film: String,
        output: String,
        cctK: Double?,
        filters: List<String>,
        aging: String?,
        cross: Boolean,
        adjustments: Adjustments = Adjustments(),
        userPreset: String? = null,
    ) : this(LookSpec(film, output, filters, aging, cross, cctK, adjustments), userPreset)
}

/** State of the last capture for display. */
sealed interface CaptureState {
    data object Idle : CaptureState
    data object Capturing : CaptureState
    data object Developing : CaptureState
    /** Multiple exposure: [done] of [total] partial exposures captured, film not advanced. */
    data class Exposure(val done: Int, val total: Int) : CaptureState
    data class Saved(val uri: Uri, val dng: File, val millis: Long) : CaptureState
    /** Image of a film roll exposed (docs/23): no view until developing. */
    data class Exposed(val roll: String, val frame: Int, val length: Int) : CaptureState
    data class Failed(val message: String) : CaptureState
}

/**
 * Capture v1 (docs/12 M3): single raw frame → DNG + recipe in the app → development in full quality in the
 * background ([DevelopService]) → JPEG into the MediaStore. [secureSince]: camera from the lock screen since this
 * point in time (ms); a multi-image started before then stays invisible and untouched.
 */
class Capture(context: Context, private val secureSince: Long? = null) {
    private val appContext = context.applicationContext
    val service = DevelopService.get(context)
    val rollService = RollService.get(context)
    val location = LocationSource(context.applicationContext)
    private val _state = MutableStateFlow<CaptureState>(CaptureState.Idle)
    val state: StateFlow<CaptureState> = _state

    /**
     * Multiple exposure (docs/13 §4.1, docs/26): partial exposures of this image already captured. They are in
     * pending.json next to the captures ([PendingExposures]) and so survive a new viewfinder and a restart.
     */
    private val pendingStore = PendingExposures(service.store.shotsDir)
    private val pending = mutableListOf<PendingExposures.Part>()
    /** Film and output of the first partial exposure (apply to all, docs/26 §3); null without partial exposures. */
    var pendingLook: Pair<String, String>? = null
        private set
    /** Number of exposures of the started image (2 or 3); 0 without partial exposures. */
    var pendingTotal = 0
        private set
    val pendingExposures: Int get() = synchronized(pending) { pending.size }
    /** First partial exposure (for the ghost image after a restart or from the gallery). */
    val firstPending: File? get() = synchronized(pending) { pending.firstOrNull()?.file }

    /**
     * Lock screen: pending.json belongs to an image started before the session. It is neither loaded (no
     * ghost image from old photos) nor overwritten; partial exposures of this session stay in memory only.
     */
    private var foreignPending = false

    init { reloadPending() }

    /** Read the state from pending.json (e.g. after the gallery has created a first exposure). */
    fun reloadPending() = synchronized(pending) {
        val st = pendingStore.load()
        foreignPending = secureSince != null && st != null && st.parts.any { app.nlg.core.media.shotMillis(it.file) < secureSince }
        if (foreignPending) return@synchronized
        pending.clear()
        st?.parts?.let(pending::addAll)
        pendingLook = st?.let { it.film to it.output }
        pendingTotal = st?.total ?: 0
    }

    private fun savePending() = synchronized(pending) {
        val look = pendingLook
        if (pending.isEmpty() || look == null) {
            pendingLook = null
            pendingTotal = 0
            if (!foreignPending) pendingStore.save(null)
        } else if (!foreignPending) pendingStore.save(PendingExposures.State(look.first, look.second, pendingTotal, pending.toList()))
    }

    /** Discard partial exposures (e.g. block deselected). */
    fun discardExposures() = synchronized(pending) {
        pending.forEach { it.file.delete() }
        pending.clear()
        savePending()
    }

    /** Camera: one capture after the other (only fetch frames, which is fast). */
    private val cameraLock = Mutex()

    /**
     * The camera is currently capturing (set under [cameraLock]). Unlike [state] the flag stays set until the end of the
     * capture: the development of an earlier photo sets Developing or Saved in [state], even while a
     * long exposure or series is still running.
     */
    private val _cameraBusy = MutableStateFlow(false)
    val cameraBusy: StateFlow<Boolean> = _cameraBusy

    /** Queued shutter releases: wait for the camera while a capture is running. */
    private val _waiting = MutableStateFlow(0)
    val waiting: StateFlow<Int> = _waiting

    /** Photos that have been released but are not yet fully developed, across all viewfinders. */
    val inWork: StateFlow<Int> get() = inWorkCount

    companion object {
        /**
         * Processing has two stages: merge and recipe (CPU) and development (raw stage on the CPU,
         * film on the GPU). Per stage only one capture runs at a time, in the order of the captures, also
         * across several viewfinders. The next capture already merges while the previous one is being developed
         * (measured on the Pixel on 2026-11-17: merge 0.7-4 s, development about 4 s per photo).
         */
        private val mergeLock = Mutex()
        private val developLock = Mutex()

        /**
         * Keeps running when the viewfinder goes (e.g. switch to the gallery): otherwise Compose would cancel with the screen
         * also merge and development, and the photo would stay undeveloped.
         */
        private val processScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        private val inWorkCount = MutableStateFlow(0)

        /** Captures in progress (for [DevelopForegroundService]). */
        internal val inWorkFlow: StateFlow<Int> get() = inWorkCount
        internal val inWorkNow: Int get() = inWorkCount.value

        /** Queue at most this many releases while the camera is capturing. */
        const val MAX_WAITING = 2
    }

    /** What the camera delivered before computing. */
    private class Captured(
        val file: File, val dir: File, val plan: HdrPlan, val orientation: Int,
        val place: Pair<app.nlg.core.media.Exif.Location, android.location.Location>?, val appSettings: AppSettings,
        /** Single image (already written as [file]), series from the ring or exposure bracket. */
        val single: ViewfinderCamera.Shot? = null,
        val series: List<ViewfinderCamera.Shot> = emptyList(),
        val bracket: List<ViewfinderCamera.Shot> = emptyList(),
        /** Long exposure (docs/25): already stacked to [file]. */
        val long: RecipeLong? = null,
        /** Burst (docs/50 C1): the frames in the order of the capture, the first one is the photo. */
        val burst: List<ViewfinderCamera.Shot> = emptyList(),
        /** Time of the shutter release (not of computing). */
        val capturedAt: String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.ROOT).format(Date()),
    )

    /**
     * Captures (camera thread) and develops afterwards; returns the URI of the JPEG. exposures > 1: multiple exposure,
     * the first captures stay as partial exposures (result null), the last one develops all together.
     *
     * Two phases: first the camera fetches all frames (also the short highlight frames right after the series), after that
     * the shutter is free again. Merge and development then run in the background, capture by capture. Before that
     * the merge (2–3 s on the Pixel) was part of the capture, and a second tap got lost.
     */
    suspend fun takeAndDevelop(camera: ViewfinderCamera, info: CameraCapabilities, selection: FilmSelection,
                               settings: Viewfinder.FilmSettings?, roll: Float? = null, exposures: Int = 1,
                               focus: RecipeFocus? = null, hdr: HdrPlan? = null, underEv: Double = 0.0,
                               deviceOrientation: Int = 0, face: List<Double>? = null, viewMeter: Double? = null,
                               filmRoll: String? = null, long: LongPlan? = null,
                               multiEv: Pair<Double, Double>? = null,
                               multiPose: app.nlg.core.media.ExposurePose? = null,
                               bokeh: app.nlg.core.media.RecipeBokeh? = null,
                               burst: BurstPlan? = null,
                               onCaptured: (() -> Unit)? = null): Uri? {
        inWorkCount.update { it + 1 }
        // Start already at the release while the app is in the foreground: after the camera phase (long exposure, series) it can
        // be in the background, and then Android refuses the start. If the capture fails, inWork falls to 0 and the
        // service ends by itself. Off the main thread: the binder call does not delay the frame request.
        processScope.launch { DevelopForegroundService.start(appContext) }
        var handedOver = false  // from the handover to processScope on, inWork counts down there
        _waiting.update { it + 1 }
        var queued = true
        try {
            val captured = try {
                cameraLock.withLock {
                    _waiting.update { it - 1 }
                    queued = false
                    _cameraBusy.value = true
                    try {
                        // From here on, leaving the viewfinder no longer aborts the capture: otherwise the abort would delete
                        // the frames already written along with the photo (audit 2026-11-26). The handover to processScope
                        // below follows without a further suspension point.
                        withContext(NonCancellable) {
                            _state.value = CaptureState.Capturing
                            if (long != null) captureLong(camera, info, long, deviceOrientation)
                            else captureFrames(camera, info, hdr, deviceOrientation, burst)
                        }
                    } finally {
                        _cameraBusy.value = false
                    }
                }
            } catch (t: Throwable) {
                if (queued) _waiting.update { it - 1 }
                // Never stay at Capturing (abort e.g. by closing the camera)
                if (t !is CancellationException) _state.value = CaptureState.Failed(t.message ?: t.javaClass.simpleName)
                else if (!queued) _state.value = CaptureState.Idle
                throw t
            }
            _state.value = CaptureState.Developing  // shutter free
            onCaptured?.invoke()  // camera phase done: capture the ghost image now, not only after merge and development
            // Canceling the caller only ends the waiting, not the processing
            handedOver = true
            return processScope.async {
                try {
                    // Before waiting for the merge (up to MAX_WAITING captures wait here): a process death no longer loses the photo
                    writeReady(captured, info, selection, settings, roll, focus, underEv, face, viewMeter, bokeh)
                    // The development lock is still taken under the merge lock. This way the order
                    // of the captures is kept, and at most two captures are in progress at the same time
                    // (one in the merge, one in development).
                    mergeLock.lock()
                    var developing = false
                    val processed = try {
                        val d = try {
                            processFrames(captured, info, selection, settings, roll, exposures, focus, underEv, face, viewMeter,
                                filmRoll, multiEv, multiPose, bokeh)
                        } catch (t: Throwable) {
                            _state.value = CaptureState.Failed(t.message ?: t.javaClass.simpleName)
                            throw t
                        }
                        developLock.lock()
                        developing = true
                        d
                    } finally {
                        mergeLock.unlock()
                    }
                    try {
                        // Film roll (docs/23): already exposed in processFrames, developing only with the roll
                        val r = processed?.roll
                        if (r != null) {
                            _state.value = CaptureState.Exposed(r.id, r.exposed, r.length)
                            null
                        } else processed?.dng?.let { develop(it) }
                    } finally {
                        if (developing) developLock.unlock()
                    }
                } finally {
                    inWorkCount.update { it - 1 }
                }
            }.await()
        } finally {
            if (!handedOver) inWorkCount.update { it - 1 }
        }
    }

    /**
     * Long exposure (docs/25): frames with fixed exposure directly into the engine's stack, result as DNG
     * to [Captured.file]. Handheld is aligned ([LongPlan.tripod] = false).
     */
    private suspend fun captureLong(camera: ViewfinderCamera, info: CameraCapabilities, plan: LongPlan,
                                    deviceOrientation: Int): Captured {
        check(camera.canBracket && camera.canCaptureRaw) { "camera cannot do long exposures" }
        val appSettings = service.settings.current
        val placeAsync = placeAsync(appSettings)
        val file = withContext(Dispatchers.IO) { service.store.newShot() }
        val orientation = DeviceOrientation.exif(info, deviceOrientation)
        val place = placeAsync.await()
        val dir = File(file.parentFile, file.nameWithoutExtension + ".burst")
        val ref = File(dir, "long_ref.dng")
        var stack: app.nlg.core.engine.LongStack? = null
        // Remember stacking errors instead of aborting: further frames are no longer stacked, the reference DNG stays
        var stackError: Throwable? = null
        try {
            val shot = camera.captureLong(ref, orientation, (plan.durationS * 1e9).toLong(), location = place?.second,
                onRef = { runCatching { stack = Developer.longStack(it.absolutePath, plan.trails, !plan.tripod) }
                    .onFailure { stackError = it } },
                onFrame = { buf, w, h, stride, black, white ->
                    if (stackError == null) runCatching { stack?.add(buf, w, h, stride, black, white) }.onFailure { stackError = it }
                })
            val result = try {
                stackError?.let { throw it }
                val st = stack ?: error("long exposure: no stack")
                withContext(Dispatchers.Default) { st.finish(file.absolutePath) }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                // Stacking or completion failed: deliver the reference DNG as a single image instead of deleting everything
                Log.w("nlg.capture", "Long exposure: stacking failed, photo from the reference frame: ${t.message}")
                stack?.close()
                check(ref.renameTo(file)) { "cannot move DNG" }
                return Captured(file, dir, HdrPlan(HdrMethod.SINGLE, frames = 1), orientation, place, appSettings,
                    single = shot.ref.copy(file = file))
            }
            Log.i("nlg.capture", "Langzeit ${plan.durationS} s: ${result.frames} Frames à ${shot.frameNs / 1e6} ms, ISO ${shot.iso}, " +
                "Verschiebung ${"%.1f".format(result.meanShift)} px")
            val long = RecipeLong(shot.spanNs / 1e9 + shot.frameNs / 1e9, result.frames, if (plan.trails) "TRAILS" else "SMOOTH")
            return Captured(file, dir, HdrPlan(HdrMethod.SINGLE, frames = 1), orientation, place, appSettings,
                single = shot.ref.copy(file = file), long = long)
        } catch (t: Throwable) {
            stack?.close()
            dir.deleteRecursively()
            file.delete()
            throw t
        }
    }

    /**
     * Last position for the DNG, read on the IO threads at the same time as the new file name: the provider queries
     * are binder calls and do not belong on the main thread before the frame request. A failure means no position.
     */
    private fun placeAsync(appSettings: AppSettings) =
        processScope.async(Dispatchers.IO) { runCatching { location.current(appSettings.location) }.getOrNull() }

    /** Phase 1: the camera only. Writes the raw frames as DNGs; nothing is computed yet. */
    private suspend fun captureFrames(camera: ViewfinderCamera, info: CameraCapabilities, hdr: HdrPlan?,
                                      deviceOrientation: Int, burst: BurstPlan? = null): Captured {
        check(camera.canCaptureRaw) { "camera delivers no RAW" }
        val appSettings = service.settings.current
        val placeAsync = placeAsync(appSettings)
        val file = withContext(Dispatchers.IO) { service.store.newShot() }
        val orientation = DeviceOrientation.exif(info, deviceOrientation)  // held landscape → landscape
        val place = placeAsync.await()  // never waits for GPS: last position or none
        val plan = hdr ?: HdrPlan(HdrMethod.SERIES, frames = ViewfinderController.BURST_FRAMES)
        val dir = File(file.parentFile, file.nameWithoutExtension + ".burst")
        try {
            return when {
                // Burst (docs/50 C1): trigger frame from the ring, then the further frames from the raw stream at the interval
                burst != null && burst.frames > 1 && camera.zslActive -> {
                    val frames = camera.captureBurst(dir, orientation, 1, place?.second, extra = burst.frames - 1,
                        extraIntervalNs = (burst.intervalS * 1e9).toLong())
                    check(frames.isNotEmpty()) { "ring buffer empty" }
                    Log.i("nlg.capture", "Burst: ${frames.size} of ${burst.frames} frames, interval ${burst.intervalS} s")
                    Captured(file, dir, HdrPlan(HdrMethod.SINGLE, frames = 1), orientation, place, appSettings,
                        burst = frames.sortedBy { it.timestampNs })
                }
                // Burst without a ring buffer (raw only on request, e.g. emulator): single raw captures at the interval
                burst != null && burst.frames > 1 -> {
                    val intervalMs = (burst.intervalS * 1000).toLong()
                    var last = 0L
                    val frames = (0 until burst.frames).map { k ->
                        if (k > 0) kotlinx.coroutines.delay((last + intervalMs - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0L))
                        last = android.os.SystemClock.elapsedRealtime()
                        camera.captureDng(File(dir, "frame$k.dng"), orientation, place?.second)
                    }
                    Log.i("nlg.capture", "Burst: ${frames.size} single frames, interval ${burst.intervalS} s")
                    Captured(file, dir, HdrPlan(HdrMethod.SINGLE, frames = 1), orientation, place, appSettings,
                        burst = frames.sortedBy { it.timestampNs })
                }
                // Exposure bracket with fixed times (docs/16 M2)
                plan.method == HdrMethod.BRACKET && camera.canBracket -> {
                    val frames = camera.captureBracket(dir, orientation, plan.evs, place?.second)
                    if (frames.size == plan.evs.size) Captured(file, dir, plan, orientation, place, appSettings, bracket = frames)
                    else {
                        // Incomplete bracket: develop the photo as a single image from the 0 EV frame, if it is missing it stays an error
                        val ref = plan.evs.indexOfFirst { it == 0.0 }.coerceAtLeast(0)
                        val zero = frames.firstOrNull { it.file.name == "frame_b$ref.dng" } ?: error("bracket incomplete")
                        Log.w("nlg.capture", "Bracket incomplete (${frames.size} of ${plan.evs.size}), photo from the 0 EV frame")
                        check(zero.file.renameTo(file)) { "cannot move DNG" }
                        Captured(file, dir, HdrPlan(HdrMethod.SINGLE, frames = 1), orientation, place, appSettings,
                            single = zero.copy(file = file))
                    }
                }
                camera.zslActive -> {
                    // Series from the ring buffer (docs/04 §3, 16 M1); with M3 the short highlight frames right behind it
                    val count = if (plan.method == HdrMethod.SINGLE) 1 else plan.frames.coerceIn(1, ViewfinderController.BURST_FRAMES)
                    val extra = if (plan.method == HdrMethod.SERIES) plan.trailing else 0  // trailing at night
                    val frames = camera.captureBurst(dir, orientation, count, place?.second, extra)
                    check(frames.isNotEmpty()) { "ring buffer empty" }
                    val short = if (plan.method == HdrMethod.SERIES_HIGHLIGHTS && camera.canBracket) {
                        // If the short highlight frames are missing (bracket incomplete or failed), the photo is
                        // developed from the series only, instead of being discarded entirely.
                        try {
                            // Incomplete highlight frames still count as failed: photo from the series only
                            camera.captureBracket(File(dir, "short"), orientation, plan.evs, place?.second)
                                .takeIf { it.size == plan.evs.size } ?: error("bracket incomplete")
                        } catch (t: Throwable) {
                            Log.w("nlg.capture", "Highlight frames missing, photo from the series only: ${t.message}")
                            emptyList()
                        }
                    } else emptyList()
                    Captured(file, dir, plan, orientation, place, appSettings, series = frames, bracket = short)
                }
                // Like the series first into the .burst folder: if the process dies in the camera phase, Leftovers cleans up the
                // folder; after the handover it rescues the frame with the provisional recipe. Written directly as the
                // final file, a DNG without recipe would stay forever.
                else -> Captured(file, dir, plan, orientation, place, appSettings,
                    single = camera.captureDng(File(dir, "frame0.dng"), orientation, place?.second))
            }
        } catch (t: Throwable) {
            dir.deleteRecursively()
            file.delete()
            throw t
        }
    }

    /** Result of [processFrames]: DNG with recipe; [roll] = exposed onto this roll (do not develop right away). */
    private class Processed(val dng: File, val roll: app.nlg.core.media.Roll?)

    /**
     * Phase 2: merge, then partial exposure or recipe; returns the DNG to develop (null = partial exposure). With
     * [filmRoll] the finished image is exposed in one go with the recipe; if the roll is meanwhile full,
     * rewound or discarded, it becomes a normal photo (recipe without roll), instead of being lost.
     */
    private suspend fun processFrames(c: Captured, info: CameraCapabilities, selection: FilmSelection,
                                      settings: Viewfinder.FilmSettings?, roll: Float?, exposures: Int,
                                      focus: RecipeFocus?, underEv: Double, face: List<Double>?,
                                      viewMeter: Double?, filmRoll: String? = null,
                                      multiEv: Pair<Double, Double>? = null,
                                      multiPose: app.nlg.core.media.ExposurePose? = null, bokeh: app.nlg.core.media.RecipeBokeh? = null): Processed? {
        val file = c.file
        val plan = c.plan
        var merged: Developer.Companion.MergeResult? = null
        var hdrInfo: RecipeHdr? = null
        var burstParts: List<File> = emptyList()  // further frames of a burst next to the DNG (docs/50 C1)
        val shot = try {
            when {
                c.burst.isNotEmpty() -> {  // burst: align, first frame = photo, the others stay as parts
                    val frames = c.burst
                    if (frames.size > 1) {
                        try {
                            val shifts = withContext(Dispatchers.Default) { Developer.alignBurst(frames.map { it.file.absolutePath }, 0) }
                            Log.i("nlg.capture", "Burst aligned, shifts $shifts")
                        } catch (t: Throwable) {
                            if (t is CancellationException) throw t
                            Log.w("nlg.capture", "Burst cannot be aligned, frames as captured: ${t.message}")
                        }
                    }
                    burstParts = frames.drop(1).mapIndexed { k, f ->
                        File(file.parentFile, file.nameWithoutExtension + "_t${k + 2}.exp").also { part ->
                            check(f.file.renameTo(part)) { "cannot keep burst frame" }
                        }
                    }
                    check(frames[0].file.renameTo(file)) { "cannot move DNG" }
                    frames[0].copy(file = file)
                }
                c.single != null -> {  // single image from the .burst folder to the final file (long exposure, bracket: already there)
                    if (c.single.file != file) check(c.single.file.renameTo(file)) { "cannot move DNG" }
                    c.single.copy(file = file)
                }
                c.series.isEmpty() -> {  // exposure bracket (M2)
                    val frames = c.bracket
                    val ref = plan.evs.indexOfFirst { it == 0.0 }.coerceAtLeast(0)
                    // If the merge fails, the frame with 0 EV stays the photo, instead of being deleted with all frames
                    val r = try {
                        withContext(Dispatchers.Default) {
                            Developer.mergeBracket(frames.map { it.file.absolutePath }, frames.map(::exposureOf), ref, file.absolutePath)
                        }
                    } catch (t: Throwable) {
                        if (t is CancellationException) throw t
                        Log.w("nlg.capture", "Bracket cannot be merged, photo from the reference frame only: ${t.message}")
                        check(frames[ref].file.renameTo(file)) { "cannot move DNG" }
                        null
                    }
                    hdrInfo = r?.let { RecipeHdr(plan.method.name, frames.size, plan.evs, 0.0, it.nEff, it.minGhost, it.baselineEv) }
                    frames[ref].copy(file = file)
                }
                else -> {  // series, with M3 with highlight frames
                    val frames = c.series
                    val highlights = c.bracket.isNotEmpty()
                    val seriesFile = if (highlights) File(c.dir, "series.dng") else file
                    if (frames.size == 1) {
                        check(frames[0].file.renameTo(seriesFile)) { "cannot move DNG" }
                    } else {
                        // If the merge fails, the release frame stays the photo (single image), instead of being
                        // deleted with all frames
                        merged = try {
                            withContext(Dispatchers.Default) {
                                Developer.merge(frames.map { it.file.absolutePath }, frames.size - 1, seriesFile.absolutePath)
                            }
                        } catch (t: Throwable) {
                            if (t is CancellationException) throw t
                            Log.w("nlg.capture", "Series cannot be merged, photo from the release frame only: ${t.message}")
                            check(frames.last().file.renameTo(seriesFile)) { "cannot move DNG" }
                            null
                        }
                    }
                    val used = if (merged != null) frames.size else 1  // frames in the photo (1: single image after a failed merge)
                    if (highlights) {
                        val short = c.bracket
                        // If merging fails (e.g. different camera module, different size), the finished
                        // series stays the photo; before that the finally deleted it too (audit 2026-11-24)
                        val r = try {
                            withContext(Dispatchers.Default) {
                                Developer.mergeBracket(listOf(seriesFile.absolutePath) + short.map { it.file.absolutePath },
                                    listOf(exposureOf(frames.last())) + short.map(::exposureOf), 0, file.absolutePath, blendRef = true)
                            }
                        } catch (t: Throwable) {
                            if (t is CancellationException) throw t
                            Log.w("nlg.capture", "Highlight frames cannot be merged, photo from the series only: ${t.message}")
                            check(seriesFile.renameTo(file)) { "cannot move DNG" }
                            null
                        }
                        hdrInfo = if (r != null) RecipeHdr(plan.method.name, used + short.size, plan.evs, 0.0,
                            merged?.nEff ?: 1.0, r.minGhost, r.baselineEv)
                        else RecipeHdr(HdrMethod.SERIES.name, used, emptyList(), underEv, merged?.nEff ?: 1.0)
                    } else if (frames.size > 1) {
                        hdrInfo = RecipeHdr(HdrMethod.SERIES.name, used, emptyList(), underEv, merged?.nEff ?: 1.0)
                    }
                    frames.last().copy(file = file)
                }
            }
        } catch (t: Throwable) {
            burstParts.forEach { it.delete() }
            dropDir(c)
            throw t
        }
        try {
            // pending.json is authoritative: another Capture instance (lock screen, viewfinder before the gallery switch)
            // may meanwhile have saved a partial exposure. Only with multiple exposure (a normal photo would otherwise take
            // foreign parts along) and not with a foreign state in lock mode (there only memory counts)
            if (exposures > 1) synchronized(pending) { if (!foreignPending) reloadPending() }
            val partial = synchronized(pending) { exposures > 1 && pending.size + 1 < exposures }
            if (partial) {  // partial exposure: do not advance the film, develop nothing
                val part = File(file.parentFile, file.nameWithoutExtension + "_m${pendingExposures + 1}.exp")
                check(file.renameTo(part)) { "cannot keep exposure" }
                val done = synchronized(pending) {
                    pending.add(PendingExposures.Part(part))
                    if (pendingLook == null) pendingLook = selection.film to selection.output
                    pendingTotal = exposures
                    pending.size
                }
                savePending()
                // Only now: until pending.json is written, the provisional recipe in the folder covers a process death
                c.dir.deleteRecursively()
                _state.value = CaptureState.Exposure(done, exposures)
                return null
            }
            // A normal photo takes no open partial exposures along
            val parts = if (exposures > 1) synchronized(pending) { pending.toList() } else emptyList()
            val base = recipeOf(c, info, selection, settings, roll, focus, face, viewMeter, bokeh, shot, merged, hdrInfo)
            fun recipe(rollId: String?, frame: Int?) = base.copy(
                exposures = parts.map { p ->  // position only with exactly one earlier exposure (docs/26 §6)
                    (multiPose?.takeIf { parts.size == 1 } ?: app.nlg.core.media.ExposurePose())
                        .toRecipe(p.file.name, multiEv?.second, source = p.source)
                } + burstParts.map { app.nlg.core.media.RecipeExposure(it.name) },
                exposureEv = multiEv?.first?.takeIf { parts.isNotEmpty() },
                roll = rollId,
                frame = frame,
            )
            val (look, total) = synchronized(pending) { pendingLook to pendingTotal }
            // All in one block on IO: a cancellation on the return of withContext must not put back parts of a written recipe
            val exposed = withContext(Dispatchers.IO) {
                handOverParts(
                    takeOff = {
                        if (parts.isNotEmpty()) {
                            synchronized(pending) { pending.removeAll(parts) }
                            savePending()
                        }
                    },
                    putBack = {
                        if (parts.isNotEmpty()) {
                            synchronized(pending) {
                                pending.addAll(0, parts.filter { it !in pending })
                                if (pendingLook == null) pendingLook = look
                                if (pendingTotal == 0) pendingTotal = total
                            }
                            savePending()
                        }
                    },
                ) {
                    val r = filmRoll?.let { id ->
                        rollService.rolls.exposeWith(id, file.name) { r -> service.store.writeRecipe(file, recipe(r.id, r.exposed)) }
                    }
                    if (filmRoll != null && r == null) Log.w("nlg.capture", "Roll $filmRoll no longer open, ${file.name} as a normal photo")
                    if (r == null) service.store.writeRecipe(file, recipe(null, null))
                    r
                }
            }
            // Only now: until the recipe is written, the provisional recipe in the folder covers a process death
            c.dir.deleteRecursively()
            return Processed(file, exposed)
        } catch (t: Throwable) {
            burstParts.forEach { it.delete() }
            dropDir(c)
            throw t
        }
    }

    /**
     * After a failure: the folder stays if it holds the provisional recipe (Leftovers rescues the photo at the next
     * start), otherwise it is deleted as before.
     */
    private fun dropDir(c: Captured) {
        if (!File(c.dir, Leftovers.READY).exists()) c.dir.deleteRecursively()
    }

    /**
     * Recipe of the capture without multiple exposure and film roll. [rollDeg] = roll angle of the device (horizon),
     * [shot] = release frame, [merged] and [hdr] = result of the merge (null for the provisional recipe).
     */
    private fun recipeOf(c: Captured, info: CameraCapabilities, selection: FilmSelection, settings: Viewfinder.FilmSettings?,
                         rollDeg: Float?, focus: RecipeFocus?, face: List<Double>?, viewMeter: Double?,
                         bokeh: app.nlg.core.media.RecipeBokeh?, shot: ViewfinderCamera.Shot,
                         merged: Developer.Companion.MergeResult?, hdr: RecipeHdr?) = Recipe(
        look = selection.look, settings = settings?.let(RecipeSettings::toNamed).orEmpty(), userPreset = selection.userPreset,
        effects = selection.effects, file = RecipeFile.of(c.appSettings), location = c.place?.first,
        capturedAt = c.capturedAt,
        camera = mapOf("id" to info.id, "width" to shot.width, "height" to shot.height,
            "exposureNs" to shot.exposureNs, "iso" to shot.iso, "mergedFrames" to (merged?.frames ?: 1),
            "nEff" to (merged?.nEff ?: 1.0), "rollDeg" to rollDeg?.toDouble(),
            // Focus of the release frame (sharpness evaluation, autofocus)
            "afState" to shot.focus?.afState?.let(ViewfinderCamera.FocusInfo::afStateName),
            "afMode" to shot.focus?.afMode?.let(ViewfinderCamera.FocusInfo::afModeName),
            "lensMoving" to shot.focus?.lensMoving, "focusDiopters" to shot.focus?.diopters?.toDouble()),
        zoom = recipeZoom(info, shot),
        hdr = hdr,
        focus = focus,
        face = face,
        viewMeter = viewMeter,
        long = c.long,
        bokeh = bokeh,  // bokeh from the viewfinder (docs/35 K6); the development service applies it as soon as the depth map is there
    )

    /**
     * Provisional recipe at the handover ([Leftovers.READY], fix for process deaths while captures wait): the recipe
     * known at release for the release frame alone, plus where that frame lies. Leftovers develops it as a single image
     * (without film roll and partial exposures) if the processing never finished. Atomic: temporary file, sync, rename.
     */
    private fun writeReady(c: Captured, info: CameraCapabilities, selection: FilmSelection, settings: Viewfinder.FilmSettings?,
                           rollDeg: Float?, focus: RecipeFocus?, underEv: Double, face: List<Double>?, viewMeter: Double?,
                           bokeh: app.nlg.core.media.RecipeBokeh?) {
        runCatching {
            val (shot, frames) = when {
                c.burst.isNotEmpty() -> c.burst[0] to listOf(c.burst[0].file)  // burst: first frame alone
                c.single != null -> c.single to listOf(c.single.file)
                c.series.isEmpty() -> {  // exposure bracket: frame with 0 EV
                    val ref = c.plan.evs.indexOfFirst { it == 0.0 }.coerceAtLeast(0)
                    c.bracket[ref] to listOf(c.bracket[ref].file)
                }
                // Series: release frame; after a failed merge it may already be series.dng (highlight frames)
                else -> c.series.last() to listOf(c.series.last().file, File(c.dir, "series.dng"))
            }
            // The release frame alone is underexposed like the series (HDR M1): as after a failed merge
            val hdr = if (c.series.size > 1) RecipeHdr(HdrMethod.SERIES.name, 1, emptyList(), underEv, 1.0) else null
            val recipe = recipeOf(c, info, selection, settings, rollDeg, focus, face, viewMeter, bokeh, shot, null, hdr)
            // Frames outside the folder (long exposure, incomplete bracket) are already the DNG itself
            val inDir = frames.filter { it.parentFile == c.dir }.map { it.name }
            c.dir.mkdirs()
            val target = File(c.dir, Leftovers.READY)
            val tmp = File(c.dir, Leftovers.READY + ".tmp")
            java.io.FileOutputStream(tmp).use { out ->
                out.write(Leftovers.readyJson(recipe, inDir).toByteArray())
                out.fd.sync()
            }
            check(tmp.renameTo(target)) { "cannot write ${target.name}" }
        }.onFailure { Log.w("nlg.capture", "Provisional recipe for ${c.file.name} not written", it) }
    }

    /**
     * Zoom of the capture (docs/14 §4.4): crop = ratio divided by the step of the module that delivered the raw
     * (from the capture data, otherwise the largest optical step below). null if there is nothing to crop.
     * Even at 1× the raw can come from the wide angle (close-up, docs/29 §5): then crop ≈ 2.
     */
    private fun recipeZoom(info: CameraCapabilities, shot: ViewfinderCamera.Shot): RecipeZoom? {
        val ratio = shot.zoomRatio
        val module = shot.moduleId?.let { info.moduleZoom[it] } ?: ZoomStops.moduleFor(ratio, info.moduleZoom.values)
        val crop = ZoomStops.crop(ratio, module)
        if (kotlin.math.abs(ratio - 1f) < 0.01f && kotlin.math.abs(crop - 1f) < 0.01f) return null
        return RecipeZoom(ratio.toDouble(), crop.toDouble())
    }

    /** Exposure of a frame as time × ISO (unit does not matter, only ratios count). */
    private fun exposureOf(s: ViewfinderCamera.Shot): Double = (s.exposureNs ?: 10_000_000L).toDouble() * (s.iso ?: 100)

    /** Develops a DNG according to its recipe (also again). */
    suspend fun develop(dng: File): Uri {
        _state.value = CaptureState.Developing
        val t0 = System.nanoTime()
        return try {
            service.develop(dng).also { _state.value = CaptureState.Saved(it, dng, (System.nanoTime() - t0) / 1_000_000) }
        } catch (t: Throwable) {
            _state.value = CaptureState.Failed(t.message ?: t.javaClass.simpleName)
            throw t
        }
    }
}

/** Long exposure (docs/25): duration in s, light trails, tripod (without alignment). */
data class LongPlan(val durationS: Double, val trails: Boolean = false, val tripod: Boolean = false)

/**
 * Burst (docs/50 C1): [frames] raw frames at least [intervalS] apart, aligned onto the first. The first is the photo, the
 * others go to the engine as further exposures (`exposures` of the recipe). Shared by the burst modes (trichrome, sequence).
 */
data class BurstPlan(val frames: Int, val intervalS: Double) {
    companion object {
        /**
         * Frames per `sequence.kind` (docs/50 #41 to #45): focal-plane shutter, slit camera, phases, multi-lens camera, photo
         * booth. At most 1 + [ViewfinderCamera.MAX_TRAILING]; each further frame costs ≈ 25 MB in memory and in the gallery.
         */
        private val SEQUENCE_FRAMES = intArrayOf(7, 7, 5, 4, 4)

        /** Burst of the look: the frame sequence goes first (like in the engine), then the three-colour separation; else null. */
        fun of(s: Viewfinder.FilmSettings?): BurstPlan? {
            val interval = s?.get("sequence.interval_s") ?: 0f
            if (interval > 0f) {
                val kind = (s?.get("sequence.kind") ?: 0f).roundToInt().coerceIn(SEQUENCE_FRAMES.indices)
                return BurstPlan(SEQUENCE_FRAMES[kind], interval.toDouble())
            }
            if (!((s?.get("trichrome.amount") ?: 0f) > 0f)) return null
            return BurstPlan(3, (s?.get("trichrome.interval_s") ?: 0.5f).toDouble())
        }
    }
}

/**
 * Multiple exposure: the partial exposures leave pending.json ([takeOff]) before the recipe that uses them is written
 * ([write]). A process death in between then leaves at most an orphaned `.exp`, never one that a finished photo and
 * the started image share (discarding or reusing it broke the photo). If [takeOff] or [write] fails, [putBack]
 * restores the started image.
 */
internal inline fun <T> handOverParts(takeOff: () -> Unit, putBack: () -> Unit, write: () -> T): T =
    try {
        takeOff()
        write()
    } catch (t: Throwable) {
        runCatching(putBack)
        throw t
    }
