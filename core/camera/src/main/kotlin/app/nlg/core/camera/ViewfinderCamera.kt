package app.nlg.core.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.HardwareBuffer
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.DngCreator
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Range
import android.view.Surface
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.pow

/**
 * Viewfinder stream (docs/07 §2, 12 M1): Camera2 → ImageReader (PRIVATE, GPU-readable) → HardwareBuffer without copy.
 * [onFrame] runs on the camera thread; the buffer is valid only during the call.
 * With raw capability a second output runs (RAW_SENSOR, largest resolution) for captures as DNG (12 M3).
 */
class ViewfinderCamera(
    context: Context,
    val camera: CameraCapabilities,
    private val onFrame: (buffer: HardwareBuffer, timestampNs: Long) -> Unit,
    /**
     * Neutral color of the camera (SENSOR_NEUTRAL_COLOR_POINT, camera RGB) from the running viewfinder and whether the camera's
     * white balance has settled. Every frame until the first settled value, afterwards about 3× per second.
     */
    private val onNeutral: ((neutral: DoubleArray, settled: Boolean) -> Unit)? = null,
    /** Size of the raw ring buffer (zero shutter lag, docs/04 §6, tier A); 0 = off. Reduced for large sensors. */
    zslFrames: Int = 0,
    /** Focus state (CONTROL_AF_STATE) from the running viewfinder, on every change (camera thread). */
    private val onFocusState: ((Int) -> Unit)? = null,
    /**
     * Faces of the camera (docs/18 §3.1) as long as [setFaceDetect] is on: rectangles in pixels of the active area
     * (or of the zoomed image field with CONTROL_ZOOM_RATIO), about 10× per second, also empty (camera thread).
     */
    private val onFaces: ((List<Face>) -> Unit)? = null,
) : AutoCloseable {
    /**
     * Face from STATISTICS_FACES: [rect] = left, top, right, bottom; [score] 1 … 100; [id] −1 without identifier;
     * [eyes] the eyes (x, y on the sensor), only at level FULL (docs/18 §7), otherwise empty.
     */
    data class Face(val rect: IntArray, val score: Int, val id: Int, val eyes: List<IntArray> = emptyList())

    private val manager = context.getSystemService(CameraManager::class.java)
    // Read properties before the HandlerThreads: if the call throws, no threads are left without an owner
    private val characteristics: CameraCharacteristics = manager.getCameraCharacteristics(camera.id)
    /** Ring buffer size within the memory budget ([BurstPick.ringFrames]): 50 MP raw would otherwise pin about 1 GB. */
    private val ringFrames: Int = BurstPick.ringFrames(zslFrames, camera.rawSizes.maxOfOrNull { it.width.toLong() * it.height } ?: 0L)
    private val thread = HandlerThread("nlg-camera").apply { start() }
    private val handler = Handler(thread.looper)
    private val previewThread = HandlerThread("nlg-preview", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val previewHandler = Handler(previewThread.looper)
    // Camera callbacks run on the camera thread. close() ends it, but onClosed (device.close() is asynchronous)
    // only comes afterwards. The executor therefore posts only while the camera is open; otherwise the callback runs
    // directly in the calling thread (no "sending message to a Handler on a dead thread").
    private val threadLock = Any()
    private val executor = Executor { r ->
        val posted = synchronized(threadLock) { !closed && handler.post(r) }
        if (!posted) r.run()
    }
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var rawReader: RawOutput? = null
    private var targetFps = 30
    /** Auto mode exposes a full frame duration at the analog ISO maximum (FpsChoice.dark): then frame rate range with
     *  low lower bound, so that the time may become longer. */
    @Volatile private var dark = false

    // --- Modules of the logical camera (docs/29 §5) ---------------------------------------------------------------
    /** Characteristics of the physical modules (wide angle, main, tele) for DNG and black/white level of their raw. */
    private val moduleChars: Map<String, CameraCharacteristics> = camera.physicalCameraIds.mapNotNull { id ->
        runCatching { id to manager.getCameraCharacteristics(id) }.getOrNull()
    }.toMap()
    /** Module per raw image (timestamp → module), reported by the multi-resolution raw output; null = logical camera. */
    private val moduleByTs = object : LinkedHashMap<Long, String?>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, String?>?) = size > 128
    }

    private fun noteModule(ts: Long, module: String?) = synchronized(moduleByTs) { moduleByTs[ts] = module }
    private fun moduleOf(ts: Long): String? = synchronized(moduleByTs) { moduleByTs[ts] }

    /** Characteristics of the sensor that delivered the raw with timestamp [ts]. */
    private fun charsOf(ts: Long): CameraCharacteristics = moduleOf(ts)?.let { moduleChars[it] } ?: characteristics

    /** Capture data of this module (otherwise those of the logical camera). */
    private fun resultOf(res: TotalCaptureResult, ts: Long): CaptureResult =
        moduleOf(ts)?.let { m -> runCatching { res.physicalCameraResults[m] }.getOrNull() } ?: res

    /**
     * Result of a capture. [zoomRatio] as at the viewfinder, [moduleId] the physical module that delivered the raw
     * (logical camera with several modules; null = unknown or only one).
     */
    data class Shot(val file: File, val width: Int, val height: Int, val timestampNs: Long, val exposureNs: Long?, val iso: Int?,
                    val zoomRatio: Float = 1f, val moduleId: String? = null, val focus: FocusInfo? = null)

    /**
     * Focus of a frame from its capture data: state of the autofocus (CONTROL_AF_STATE), whether the lens is moving
     * (LENS_STATE) and the focus distance in diopters (0 = infinity).
     */
    data class FocusInfo(val afMode: Int?, val afState: Int?, val lensMoving: Boolean?, val diopters: Float?) {
        override fun toString(): String =
            "AF ${afModeName(afMode)}/${afStateName(afState)}, lens ${if (lensMoving == true) "moving" else if (lensMoving == false) "still" else "?"}, " +
                "${diopters?.let { "%.2f dpt".format(java.util.Locale.ROOT, it) } ?: "? dpt"}"

        companion object {
            fun of(r: CaptureResult) = FocusInfo(r.get(CaptureResult.CONTROL_AF_MODE), r.get(CaptureResult.CONTROL_AF_STATE),
                r.get(CaptureResult.LENS_STATE)?.let { it == CaptureResult.LENS_STATE_MOVING }, r.get(CaptureResult.LENS_FOCUS_DISTANCE))

            fun afModeName(m: Int?) = when (m) {
                CaptureResult.CONTROL_AF_MODE_OFF -> "OFF"; CaptureResult.CONTROL_AF_MODE_AUTO -> "AUTO"
                CaptureResult.CONTROL_AF_MODE_MACRO -> "MACRO"; CaptureResult.CONTROL_AF_MODE_CONTINUOUS_VIDEO -> "CVIDEO"
                CaptureResult.CONTROL_AF_MODE_CONTINUOUS_PICTURE -> "CPICTURE"; CaptureResult.CONTROL_AF_MODE_EDOF -> "EDOF"
                else -> "?"
            }

            fun afStateName(s: Int?) = when (s) {
                CaptureResult.CONTROL_AF_STATE_INACTIVE -> "INACTIVE"
                CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN -> "PASSIVE_SCAN"
                CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED -> "PASSIVE_FOCUSED"
                CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN -> "ACTIVE_SCAN"
                CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED -> "FOCUSED_LOCKED"
                CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED -> "NOT_FOCUSED_LOCKED"
                CaptureResult.CONTROL_AF_STATE_PASSIVE_UNFOCUSED -> "PASSIVE_UNFOCUSED"
                else -> "?"
            }
        }
    }

    // --- Zoom and focus (docs/14 §4.1), read on the camera thread ------------------------------------------
    @Volatile private var zoom = 1f
    private var meterRegion: MeteringRectangle? = null
    private var aeLock = false
    private var meterExposure = false  // tapped region also applies to exposure (long press)
    private var afAuto = false   // after tapping: AF in mode AUTO instead of continuous
    private var lastAfState = -1
    /** Region of the automatic focus point (face) in continuous AF; null = center ([centerAfRegion]). */
    private var autoRegion: MeteringRectangle? = null
    /** Exposure region of the automatic point if it differs from the focus region (eye: focus on the eye, exposure on the face). */
    private var autoAeRegion: MeteringRectangle? = null
    @Volatile private var faceDetect = false
    private var faceFrames = 0
    private val afModes = characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)?.toSet().orEmpty()
    private val maxAfRegions = characteristics.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
    private val maxAeRegions = characteristics.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0
    private val activeArray = characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)

    // --- HDR (docs/16) -----------------------------------------------------------------------------------------
    @Volatile private var aeCompensationSteps = 0
    private val aeRange = characteristics.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
    private val aeStep = characteristics.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toDouble() ?: 0.0
    private val exposureRange = characteristics.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
    private val isoRange = characteristics.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
    private val whiteLevel = characteristics.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL) ?: 1023
    private val blackLevel = characteristics.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)?.getOffsetForIndex(0, 0) ?: 0
    private val maxAnalogIso = characteristics.get(CameraCharacteristics.SENSOR_MAX_ANALOG_SENSITIVITY) ?: isoRange?.upper ?: 0

    /** Exposure of the auto mode in the newest frame (time in ns, ISO), basis of the exposure bracket. */
    @Volatile var lastExposureNs: Long = 0
        private set
    /** Noise profile (S, O) of the running viewfinder frame (SENSOR_NOISE_PROFILE, mean of the channels); null = unknown. */
    @Volatile var noiseProfile: Pair<Double, Double>? = null
        private set
    @Volatile var lastIso: Int = 0
        private set

    /** Statistics of the newest raw frame in the ring buffer (docs/16 §4), about every 0.5 s; null without ring buffer. */
    val rawStats: RawStats? get() = sampling.rawStats
    private var statsCounter = 0

    /** Fixed times per request possible (MANUAL_SENSOR): exposure bracket (M2) and short highlight frames (M3). */
    val canBracket: Boolean
        get() = rawReader != null && "MANUAL_SENSOR" in camera.capabilities && exposureRange != null && isoRange != null

    /** Exposure compensation of the auto mode in EV (M1: darker to protect highlights; brightening of dark scenes: brighter); rounded to the camera's steps. */
    fun setExposureCompensation(ev: Double) {
        val steps = if (aeStep > 0 && aeRange != null) (ev / aeStep).let { kotlin.math.round(it).toInt() }
            .coerceIn(aeRange.lower, aeRange.upper) else 0
        if (steps == aeCompensationSteps) return
        aeCompensationSteps = steps
        compSettle.changed(steps, android.os.SystemClock.elapsedRealtime())
        handler.post { restart() }
    }

    // Statistics only after the new compensation has settled (docs/16 §4.2)
    private val compSettle = CompSettle()

    /**
     * The raw statistics belong to the compensation currently set: The AE has settled after the last change
     * (or the time limit is up), and [rawStats] comes from a frame after that. Otherwise the HDR auto mode should not change k
     * based on it.
     */
    val hdrStatsFresh: Boolean
        get() = rawStats != null && compSettle.settled && sampling.rawStatsTs >= compSettle.settledFromTs

    /** Compensation actually set in EV. */
    val exposureCompensationEv: Double get() = aeCompensationSteps * aeStep

    // Effect of the compensation on the measured exposure (AppliedComp, docs/22 §6)
    private val appliedComp = AppliedComp()

    /** Measured effect of the compensation in EV (positive = brighter); differs from [exposureCompensationEv] if the AE does not follow 1:1. */
    val appliedCompensationEv: Double get() = appliedComp.ev

    /** Current zoom ratio. */
    val zoomRatio: Float get() = zoom

    /** Set zoom (within the camera's range); viewfinder and capture the same. */
    fun setZoom(ratio: Float) {
        val r = camera.zoomRange?.let { ratio.coerceIn(it.first, it.second) } ?: 1f
        if (r == zoom) return
        zoom = r
        handler.post { restart() }
    }

    /**
     * Focus on [region] (sensor coordinates of the active area, [MeteringGeometry.region]): AF in mode AUTO with
     * trigger, afterwards the focus stays put. [lockExposure]: meter exposure at the spot and lock it; otherwise
     * it stays automatic. Without autofocus only the metering (with [lockExposure]).
     */
    fun focusAt(region: IntArray, lockExposure: Boolean) {
        handler.post {
            meterRegion = MeteringRectangle(region[0], region[1], region[2] - region[0], region[3] - region[1],
                MeteringRectangle.METERING_WEIGHT_MAX - 1)
            meterExposure = lockExposure
            aeLock = lockExposure
            afAuto = camera.hasAutoFocus && CameraCharacteristics.CONTROL_AF_MODE_AUTO in afModes
            restart()
            if (afAuto) trigger(CaptureRequest.CONTROL_AF_TRIGGER_START)
        }
    }

    /** Face detection of the camera on or off (only if the camera has it, [CameraCapabilities.faceDetectMode]). */
    fun setFaceDetect(on: Boolean) {
        val want = on && camera.faceDetectMode != 0 && onFaces != null
        if (want == faceDetect) return
        faceDetect = want
        handler.post { restart() }
    }

    /**
     * Region of the automatic focus point (docs/18 §3.1) in continuous AF, without trigger; applies as long as no
     * point is tapped. null = no regions (the camera decides, mostly center-weighted).
     */
    fun setAutoRegion(region: IntArray?, exposure: IntArray? = null) {
        fun rect(it: IntArray) = MeteringRectangle(it[0], it[1], it[2] - it[0], it[3] - it[1], MeteringRectangle.METERING_WEIGHT_MAX - 1)
        handler.post {
            autoRegion = region?.let(::rect)
            autoAeRegion = exposure?.takeIf { region != null }?.let(::rect)
            if (meterRegion == null) restart()
        }
    }

    /** Back to continuous autofocus and free exposure. */
    fun resetFocus() {
        handler.post {
            val wasAuto = afAuto
            meterRegion = null
            meterExposure = false
            aeLock = false
            afAuto = false
            if (wasAuto) trigger(CaptureRequest.CONTROL_AF_TRIGGER_CANCEL)
            restart()
        }
    }

    private fun restart() {
        if (longRunning) return  // long exposure owns the continuous request; its end restarts it
        val s = session ?: return
        val dev = device ?: return
        val r = reader ?: return
        runCatching { startRepeating(s, dev, r.surface) }
    }

    private fun trigger(value: Int) {
        val s = session ?: return
        val dev = device ?: return
        val r = reader ?: return
        runCatching {
            val req = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(r.surface)
                controls(this)
                set(CaptureRequest.CONTROL_AF_TRIGGER, value)
            }.build()
            s.capture(req, repeatingCallback, handler)
        }
    }

    private val shadingMapOn: Boolean = characteristics
        .get(android.hardware.camera2.CameraCharacteristics.STATISTICS_INFO_AVAILABLE_LENS_SHADING_MAP_MODES)
        ?.contains(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE_ON) == true

    private val toneMapModes = characteristics.get(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES)?.toSet().orEmpty()

    private val edgeOff = characteristics.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES)
        ?.contains(CaptureRequest.EDGE_MODE_OFF) == true
    private val noiseMinimal = characteristics.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)
        ?.contains(CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL) == true

    /** sRGB encoding as a curve (Pixel: no PRESET_CURVE, but CONTRAST_CURVE with up to 81 points). */
    private val srgbCurve: android.hardware.camera2.params.TonemapCurve? = run {
        val maxPoints = characteristics.get(CameraCharacteristics.TONEMAP_MAX_CURVE_POINTS) ?: 0
        if (CaptureRequest.TONEMAP_MODE_CONTRAST_CURVE !in toneMapModes || maxPoints < 2) return@run null
        val pts = SrgbCurve.points(minOf(maxPoints, 64))
        android.hardware.camera2.params.TonemapCurve(pts, pts, pts)
    }

    /**
     * Focus region in the center, about as large as the viewfinder's focus circle. Without a region the Pixel in
     * continuous AF chooses itself and often focused on a near object at the edge instead of the center (2026-11-22).
     */
    private fun centerAfRegion(): MeteringRectangle? {
        if (maxAfRegions <= 0 || activeArray == null) return null
        val crop = if (camera.zoomRatioControl && android.os.Build.VERSION.SDK_INT >= 30) 1f else zoom
        val r = MeteringGeometry.region(0.5f, 0.5f, activeArray.width(), activeArray.height(), crop, CENTER_AF_SHARE)
        return MeteringRectangle(r[0], r[1], r[2] - r[0], r[3] - r[1], MeteringRectangle.METERING_WEIGHT_MAX - 1)
    }

    /** Zoom, focus and metering onto a request (viewfinder, trigger, raw). */
    private fun controls(b: CaptureRequest.Builder) {
        b.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
        // Pure sRGB curve instead of the camera's tone curve: The viewfinder linearizes the image with sRGB (film_common.glsl).
        // With the camera's own S-curve and brightening, the viewfinder was higher in contrast, more saturated and much brighter
        // at night than the photo from the raw. The raw stays unaffected.
        if (CaptureRequest.TONEMAP_MODE_PRESET_CURVE in toneMapModes) {
            b.set(CaptureRequest.TONEMAP_MODE, CaptureRequest.TONEMAP_MODE_PRESET_CURVE)
            b.set(CaptureRequest.TONEMAP_PRESET_CURVE, CaptureRequest.TONEMAP_PRESET_CURVE_SRGB)
        } else if (srgbCurve != null) {
            b.set(CaptureRequest.TONEMAP_MODE, CaptureRequest.TONEMAP_MODE_CONTRAST_CURVE)
            b.set(CaptureRequest.TONEMAP_CURVE, srgbCurve)
        }
        // No video stabilization: The Pixel turns it on by itself in the preview and crops the image
        // significantly for it (front camera ≈ 1.6×). The viewfinder then showed less than the raw photo, and faces
        // (coordinates of the whole sensor) were off (measured 2026-11-03). Optical stabilization stays.
        b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
        // No ISP sharpening and minimal ISP noise reduction, if offered (docs/07 §3): the photo is developed from the raw
        // without either, and the film model adds its own sharpness and adjacency effect. The raw output is not affected.
        if (edgeOff) b.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF)
        if (noiseMinimal) b.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL)
        if (camera.zoomRatioControl && android.os.Build.VERSION.SDK_INT >= 30) {
            b.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom)
        } else if (zoom > 1f && activeArray != null) {
            val c = MeteringGeometry.cropRegion(activeArray.width(), activeArray.height(), zoom)
            b.set(CaptureRequest.SCALER_CROP_REGION, android.graphics.Rect(c[0], c[1], c[2], c[3]))
        }
        when {
            afAuto -> b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
            CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE in afModes ->
                b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        }
        meterRegion?.let { m ->
            if (maxAfRegions > 0 && afAuto) b.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(m))
            if (maxAeRegions > 0 && meterExposure) b.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(m))
        } ?: autoRegion?.let { m ->  // automatic point (face): regions also in continuous AF
            if (maxAfRegions > 0) b.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(m))
            if (maxAeRegions > 0) b.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(autoAeRegion ?: m))
        } ?: centerAfRegion()?.let { m ->  // no point, no face: focus on the circle in the center, exposure free
            b.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(m))
        }
        if (faceDetect) b.set(CaptureRequest.STATISTICS_FACE_DETECT_MODE, camera.faceDetectMode)
        // Shading map in every request: Without it DngCreator writes no GainMap, and photos from the ring buffer
        // or the exposure bracket keep the lens's light falloff (dark corners, docs/04 §3).
        if (shadingMapOn) b.set(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE, CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE_ON)
        b.set(CaptureRequest.CONTROL_AE_LOCK, aeLock)
        if (aeCompensationSteps != 0) b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, aeCompensationSteps)
    }

    /** Zoom and module from the capture data (if values are missing, the chosen level). */
    private fun shotZoom(r: CaptureResult, ts: Long): Pair<Float, String?> {
        val ratio = (if (android.os.Build.VERSION.SDK_INT >= 30) r.get(CaptureResult.CONTROL_ZOOM_RATIO) else null) ?: zoom
        // Module of the raw: reported by the multi-resolution output (docs/29 §5), otherwise the active one from the capture data
        val module = moduleOf(ts)
            ?: r.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
        return ratio to module
    }

    /** Raw captures possible (camera with raw capability and session with raw output). */
    val canCaptureRaw: Boolean get() = rawReader != null

    /** Thread ID of the camera thread (for ADPF hints) once the first frame is there; otherwise 0. */
    @Volatile var threadId: Int = 0
        private set

    /** DNG color matrices of the camera (for the scene light from the white balance, docs/12 §9); null without ColorMatrix1. */
    data class ColorTags(val cm1: DoubleArray, val cm2: DoubleArray?, val cc1: DoubleArray?, val cc2: DoubleArray?,
                         val illuminant1: Int, val illuminant2: Int)

    val colorTags: ColorTags? by lazy { colorTagsOf(characteristics) }

    /** Color tags of the camera, also for the properties of the physical camera behind a frame (module change). */
    private fun colorTagsOf(ch: CameraCharacteristics): ColorTags? {
        fun m(key: CameraCharacteristics.Key<android.hardware.camera2.params.ColorSpaceTransform>): DoubleArray? =
            ch.get(key)?.let { t -> DoubleArray(9) { i -> t.getElement(i % 3, i / 3).toDouble() } }
        val cm1 = m(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1) ?: return null
        return ColorTags(cm1, m(CameraCharacteristics.SENSOR_COLOR_TRANSFORM2), m(CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM1),
            m(CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM2),
            ch.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1) ?: 21,
            ch.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT2)?.toInt() ?: 21)
    }

    /**
     * Exposure of every viewfinder frame (docs/22 §6): sensor timestamp, true exposure (time in s × ISO/100 ×
     * boost/100, [ExposureReport.exposure]) and exposure compensation of the auto mode in this frame in EV (negative =
     * darker).
     */
    @Volatile var onExposure: ((Long, Double, Double) -> Unit)? = null

    /**
     * Camera lost after opening (onDisconnected/onError, e.g. another app takes it in split screen
     * or the camera service restarts), with reason; camera thread. After that this instance delivers nothing anymore; the
     * caller closes it and reopens. Not after [close].
     */
    @Volatile var onLost: ((String) -> Unit)? = null

    private var neutralFrames = 0
    private var neutralSettled = false

    private val boostReported = CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST in characteristics.availableCaptureResultKeys

    /** Exposure of a complete result to the viewfinder (docs/22 §6); replaces an early report. */
    private fun reportExposure(r: TotalCaptureResult) {
        val cb = onExposure ?: return
        val ts = r.get(CaptureResult.SENSOR_TIMESTAMP) ?: return
        val t = r.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: return
        val iso = r.get(CaptureResult.SENSOR_SENSITIVITY) ?: return
        val boost = r.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST) ?: 100
        // Compensation per frame: The viewfinder uses it to back out the HDR underexposure exactly for this frame, namely
        // its measured effect (AppliedComp), not the reported compensation
        val comp = ExposureReport.compEv(r.get(CaptureResult.CONTROL_AE_EXPOSURE_COMPENSATION), aeStep)
        val e = ExposureReport.exposure(t, iso, boost)
        cb(ts, e, appliedComp.update(ts, e, comp))
    }

    // Early report (docs/22 §6): The image often comes before its result; only on the camera thread
    private val early = EarlyExposure()

    /** Start of the exposure: remember the timestamp; with fixed exposure (AE off) report it right away from the request. */
    private fun exposureStarted(request: CaptureRequest, ts: Long, frameNumber: Long) {
        early.started(frameNumber, ts)
        val cb = onExposure ?: return
        if (request.get(CaptureRequest.CONTROL_AE_MODE) != CaptureRequest.CONTROL_AE_MODE_OFF) return
        val e = EarlyExposure.exposureOf(request.get(CaptureRequest.SENSOR_EXPOSURE_TIME),
            request.get(CaptureRequest.SENSOR_SENSITIVITY),
            request.get(CaptureRequest.CONTROL_POST_RAW_SENSITIVITY_BOOST) ?: 100, boostSupported = false) ?: return
        cb(ts, e, 0.0)
    }

    /** Partial result: if time and ISO are already in it, report the exposure before the complete result. */
    private fun exposureProgressed(request: CaptureRequest, partial: CaptureResult) {
        val cb = onExposure ?: return
        val ts = partial.get(CaptureResult.SENSOR_TIMESTAMP) ?: early.timestampOf(partial.frameNumber) ?: return
        val e = EarlyExposure.exposureOf(partial.get(CaptureResult.SENSOR_EXPOSURE_TIME),
            partial.get(CaptureResult.SENSOR_SENSITIVITY), partial.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST),
            boostReported) ?: return
        // Compensation from the partial result, otherwise from the request (it holds what this frame is supposed to get)
        val steps = partial.get(CaptureResult.CONTROL_AE_EXPOSURE_COMPENSATION)
            ?: request.get(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION)
        cb(ts, e, appliedComp.update(ts, e, ExposureReport.compEv(steps, aeStep)))
    }

    private val repeatingCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureStarted(session: CameraCaptureSession, request: CaptureRequest, timestamp: Long, frameNumber: Long) {
            // First frame of the new continuous request with raw after a series: from it on, the ring buffer accepts images again
            if (request.tag === RING_TAG && ringFrom == Long.MAX_VALUE) ringFrom = timestamp
            exposureStarted(request, timestamp, frameNumber)
        }

        override fun onCaptureProgressed(session: CameraCaptureSession, request: CaptureRequest, partialResult: CaptureResult) {
            exposureProgressed(request, partialResult)
        }

        override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, r: TotalCaptureResult) {
            if (ringFrames > 1) r.get(CaptureResult.SENSOR_TIMESTAMP)?.let { ts ->  // capture data for the raw frame
                // Keep data for frames in the ring buffer on eviction (up to at most RESULTS_MAX entries)
                val oldest = synchronized(ring) { ring.firstOrNull()?.let { runCatching { it.timestamp }.getOrNull() } }
                    ?: Long.MAX_VALUE
                // Also the trailing frames of a series: their data are read only after the ring frames are written
                results.put(ts, r, protectFrom = minOf(oldest, protectTs))
            }
            r.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.let { lastExposureNs = it }
            r.get(CaptureResult.SENSOR_NOISE_PROFILE)?.takeIf { it.isNotEmpty() }?.let { p ->  // mean of the channels
                noiseProfile = p.sumOf { it.first } / p.size to p.sumOf { it.second } / p.size
            }
            r.get(CaptureResult.SENSOR_SENSITIVITY)?.let { lastIso = it }
            // Only frames of the auto mode decide about dark, not the fixed times of an exposure bracket
            if (request.get(CaptureRequest.CONTROL_AE_MODE) != CaptureRequest.CONTROL_AE_MODE_OFF) {
                // Compensation settled: the next raw statistics immediately, not only after STATS_EVERY frames
                r.get(CaptureResult.SENSOR_TIMESTAMP)?.let { ts ->
                    if (compSettle.result(ts, r.get(CaptureResult.CONTROL_AE_EXPOSURE_COMPENSATION),
                            r.get(CaptureResult.CONTROL_AE_STATE), android.os.SystemClock.elapsedRealtime())) statsCounter = 0
                }
                val d = FpsChoice.dark(dark, lastExposureNs, lastIso, maxAnalogIso, targetFps)
                if (d != dark) {
                    dark = d
                    android.util.Log.i("nlg.camera", "Frame rate: ${if (d) "dark, long time allowed" else "bright"} " +
                        "(${lastExposureNs / 1_000_000} ms, ISO $lastIso)")
                    handler.post { restart() }
                }
            }
            reportExposure(r)
            if (faceDetect && faceFrames++ % 3 == 0) onFaces?.let { cb ->  // ≈ 10× per second at 30 fps
                val faces = r.get(CaptureResult.STATISTICS_FACES) ?: return@let
                if (faces.isNotEmpty() && android.util.Log.isLoggable("nlg.camera", android.util.Log.VERBOSE)) {
                    android.util.Log.v("nlg.camera", "Crop ${r.get(CaptureResult.SCALER_CROP_REGION)}, zoom " +
                        "${if (android.os.Build.VERSION.SDK_INT >= 30) r.get(CaptureResult.CONTROL_ZOOM_RATIO) else null}, Stabilisierung ${r.get(CaptureResult.CONTROL_VIDEO_STABILIZATION_MODE)}, " +
                        "Bildfeld ${r.get(CaptureResult.STATISTICS_FACE_DETECT_MODE)}")
                }
                cb(faces.map { f ->
                    val b = f.bounds
                    Face(intArrayOf(b.left, b.top, b.right, b.bottom), f.score,
                        if (f.id == android.hardware.camera2.params.Face.ID_UNSUPPORTED) -1 else f.id,
                        listOfNotNull(f.leftEyePosition, f.rightEyePosition).map { intArrayOf(it.x, it.y) })
                })
            }
            onFocusState?.let { cb ->
                val af = r.get(CaptureResult.CONTROL_AF_STATE) ?: return@let
                if (af != lastAfState) {
                    lastAfState = af
                    cb(af)
                }
            }
            val cb = onNeutral ?: return
            val frame = neutralFrames++
            if (neutralSettled && frame % 10 != 0) return
            val n = r.get(CaptureResult.SENSOR_NEUTRAL_COLOR_POINT) ?: return
            // Right after the start the camera still reports its initial value (often far off). Settled means
            // CONVERGED or LOCKED; without state or after NEUTRAL_SETTLE_FRAMES the value counts anyway (some devices
            // permanently report SEARCHING in low light).
            val awb = r.get(CaptureResult.CONTROL_AWB_STATE)
            val settled = awb == null || awb == CaptureResult.CONTROL_AWB_STATE_CONVERGED ||
                awb == CaptureResult.CONTROL_AWB_STATE_LOCKED || frame >= NEUTRAL_SETTLE_FRAMES
            if (settled) neutralSettled = true
            cb(DoubleArray(3) { n[it].toDouble() }, settled)
        }
    }

    // --- Raw ring buffer (everything on the camera thread) ----------------------------------------------------------
    private val ring = ArrayDeque<Image>()
    /** Capture data for the raw frames; older ones drop out from 2 × ring + 4 entries, those in the ring only above RESULTS_MAX. */
    private val results = ResultsByTimestamp<TotalCaptureResult>(2 * ringFrames + 4, RESULTS_MAX)
    @Volatile private var zslRunning = false
    /**
     * Oldest timestamp that the ring buffer accepts. After a series, raw frames still arrive that were requested
     * before the trigger; without this limit they would land in the ring, and the next series would take them along
     * as stale. [Long.MAX_VALUE] = accept nothing until the first frame of the new continuous request.
     */
    @Volatile private var ringFrom = Long.MIN_VALUE
    /** First trailing frame of a running series: capture data from it on are kept like those of ring frames. */
    @Volatile private var protectTs = Long.MAX_VALUE
    @Volatile private var closed = false
    // Running captures (under threadLock): close() releases ring buffer and reader only once the last capture is done
    // Previously it closed images that a series was just writing as DNG, and the photo was lost (audit 2026-11-24).
    private var captures = 0
    private var releasePending = false
    // The long exposure owns the continuous request. Otherwise restart() replaced it (frame rate after 10 s of rest, zoom,
    // tap) with the viewfinder request without raw, and exposures of 15 s and 30 s always aborted.
    @Volatile private var longRunning = false

    /** Ring buffer is running: captures come without shutter lag from the last raw frames. */
    val zslActive: Boolean get() = zslRunning

    /**
     * A capture is running (also while trailing frames are being collected). The HDR auto mode should then change nothing,
     * otherwise it sets the compensation to 0 in the middle of the capture and right back again (viewfinder flashes,
     * 2026-11-24).
     */
    val ringPaused: Boolean get() = synchronized(threadLock) { captures > 0 }

    /** Frames in the ring buffer (for tests and display). */
    val zslFill: Int get() = synchronized(ring) { ring.size }

    // Diagnostics (docs/38 §13): camera images per callback of the viewfinder reader and of those fetched; only nlg-preview writes
    @Volatile private var previewArrived = 0L
    @Volatile private var previewTaken = 0L

    /**
     * Viewfinder images discarded by acquireLatestImage since the start: Each callback reports one new image; if one fetches
     * several at once, the remaining callbacks stay empty.
     */
    val previewDropped: Long get() = previewArrived - previewTaken

    /** Changes of the continuous request since the start (zoom, focus, frame rate, raw target on trigger). */
    @Volatile var requestChanges = 0L
        private set

    /** Size of the viewfinder stream (sensor orientation). */
    val size: PixelSize = TierClassifier.previewSize(camera) ?: PixelSize(1280, 960)

    /** Opens the camera and starts the stream. Needs the camera permission. */
    @SuppressLint("MissingPermission")
    suspend fun start() {
        val r = ImageReader.newInstance(size.width, size.height, ImageFormat.PRIVATE, MAX_IMAGES,
            HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE)
        reader = r
        r.setOnImageAvailableListener({ ir ->
            if (threadId == 0) threadId = Process.myTid()
            previewArrived++
            val image = ir.acquireLatestImage() ?: return@setOnImageAvailableListener
            previewTaken++
            try {
                val buffer = image.hardwareBuffer
                if (buffer != null) {
                    try {
                        onFrame(buffer, image.timestamp)
                    } finally {
                        buffer.close()
                    }
                }
            } finally {
                image.close()
            }
        }, previewHandler)

        val dev = openDevice(camera.id)
        device = dev
        val images = maxOf(RAW_IMAGES, ringFrames + 2) + BRACKET_RAW_EXTRA
        // Raw first multi-resolution (docs/29 §5: raw of the active module, 0.5× really wide), otherwise simple at the size
        // of the main sensor; viewfinder + raw is the guaranteed combination, if neither works, only the viewfinder
        val candidates = if (camera.hasRaw) listOfNotNull(
            { RawOutput.multiResolution(characteristics, images) },
            { camera.rawSizes.maxByOrNull { it.width.toLong() * it.height }?.let { RawOutput.single(it.width, it.height, images) } },
        ) else emptyList()
        var raw: RawOutput? = null
        var s: CameraCaptureSession? = null
        for (make in candidates) {
            val rr = make() ?: continue
            s = runCatching { createSession(dev, listOf(OutputConfiguration(r.surface)) + rr.outputs) }
                .onFailure { android.util.Log.w("nlg.camera", "Session with raw (${if (rr.perModule) "per module" else "simple"}) rejected: ${it.message}") }
                .getOrNull()
            if (s != null) { raw = rr; break }
            rr.close()
        }
        val session0 = s ?: createSession(dev, listOf(OutputConfiguration(r.surface)))
        rawReader = raw
        raw?.let { android.util.Log.i("nlg.camera", "Raw ${if (it.perModule) "per module (multi-resolution)" else "simple"}") }
        session = session0
        if (raw != null && ringFrames > 1) {
            raw.setListener({ ir, m -> keepInRing(ir, m) }, handler)
            zslRunning = true
        }
        startRepeating(session0, dev, r.surface)
    }

    private fun keepInRing(ir: ImageReader, module: String?) {
        // On each callback all waiting images are fetched in a loop, not just one. Otherwise after briefly
        // occupied buffers (e.g. when writing a photo) a backlog remained, and the images arrived 0.5–1.3 s too late.
        // The ring buffer keeps only the newest images as before.
        while (keepOneInRing(ir, module)) { }
    }

    /** One waiting image into the ring buffer; false if none can be fetched. */
    private fun keepOneInRing(ir: ImageReader, module: String?): Boolean {
        val img = runCatching { ir.acquireNextImage() }.getOrNull() ?: return false  // none left or all buffers occupied
        if (closed) {  // arrived after close(): release immediately, nobody closes the ring buffer anymore
            img.close()
            return false
        }
        if (img.timestamp < ringFrom) {  // requested before the restart of the ring buffer (series): stale
            img.close()
            return true
        }
        noteModule(img.timestamp, module)
        // After a change of the compensation, only evaluate frames that already have it (CompSettle)
        if (compSettle.statsAllowed(img.timestamp) && statsCounter++ % STATS_EVERY == 0) runCatching { sampling.statsOf(img) }
        synchronized(ring) {
            ring.addLast(img)
            while (ring.size > ringFrames) ring.removeFirst().close()
        }
        // Camera calibration (docs/22 §6.1): about 1× per second a raw grid; wait briefly until the result is there
        if (onCalibRaw != null) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - calibLastMs >= CALIB_EVERY_MS) {
                calibLastMs = now
                val ts = img.timestamp
                handler.postDelayed({ sampling.calibSample(ts) }, 150L)
            }
        }
        return true
    }

    /**
     * Black level 2 × 2 (index = row × 2 + column) of a raw frame. Order of the sources:
     * SENSOR_DYNAMIC_BLACK_LEVEL from [res] (only with exactly 4 values), then the black level pattern of [ch], finally
     * [blackLevel] of the logical camera. [ch] are the properties of the module that delivered the frame.
     */
    private fun blackOf(res: CaptureResult?, ch: CameraCharacteristics): FloatArray {
        res?.get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL)?.takeIf { it.size == 4 }?.let { return it }
        val pattern = ch.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)
        return FloatArray(4) { i -> (pattern?.getOffsetForIndex(i and 1, i shr 1) ?: blackLevel).toFloat() }
    }

    /**
     * Grid of the raw for the camera calibration: timestamp, camera RGB linear (3 values per cell), width, height,
     * color matrices, neutral point.
     */
    var onCalibRaw: ((Long, FloatArray, Int, Int, ColorTags, DoubleArray) -> Unit)? = null
    private var calibLastMs = 0L

    // Statistics (HDR auto mode) and camera calibration from the ring frames, each on its own threads
    private val sampling = RawSampling(::charsOf, whiteLevel, ring, { results[it] }, { reader }, { closed },
        { onCalibRaw }, ::colorTagsOf, ::blackOf)


    /**
     * Series from the ring buffer (zero shutter lag): the last [count] raw frames as DNGs in [dir], oldest first;
     * the last one is the frame at the time of the trigger. While writing, the viewfinder keeps running without raw.
     */
    private suspend fun captureBurstImpl(dir: File, orientation: Int, count: Int, location: android.location.Location? = null,
                             extra: Int = 0, extraIntervalNs: Long = 0L): List<Shot> {
        check(zslRunning) { "no RAW ring buffer" }
        val s = session ?: throw IllegalStateException("camera not started")
        val dev = device ?: throw IllegalStateException("camera not started")
        val preview = reader ?: throw IllegalStateException("camera not started")
        // Right after opening (or when the viewfinder stalls) the ring buffer is often still empty or without
        // capture data: wait until any frame with its data is there. Do not wait for the newest: If the
        // images each arrive before their data, the newest never already has its data (the removal below waits for it)
        // Then briefly until the ring has [count] frames (at most as many as it holds): After a previous photo it
        // is emptied, and a queued second photo would otherwise get only the first 1–4 frames. The frames are counted,
        // not their data (the removal waits for those); a full ring passes without waiting.
        val target = minOf(count, ringFrames).coerceAtLeast(1)
        val frameMs = maxOf(lastExposureNs / 1_000_000, 1_000L / targetFps.coerceAtLeast(1)).coerceIn(16L, 250L)
        val fillMs = target * frameMs + RING_FILL_SLACK_MS
        var waitedMs = 0L
        var size: Int
        while (true) {
            val (any, n) = withContext(handlerDispatcher) { synchronized(ring) { ring.any { it.timestamp in results } to ring.size } }
            size = n
            if (any) {
                // If the raw stream is no longer running or the time is up: take what is there
                if (n >= target || waitedMs >= fillMs || !zslRunning || session !== s) break
            } else {
                check(waitedMs < ZSL_WAIT_MS && zslRunning && session === s) { "camera not ready yet, please try again" }
            }
            kotlinx.coroutines.delay(20)
            waitedMs += 20
        }
        if (waitedMs > 0) android.util.Log.i("nlg.camera", "Ring buffer: waited $waitedMs ms, $size of $target frames")
        // Trailing frames (long series at night): raw keeps running, the next [extra] frames are collected
        // instead of being put into the ring buffer (touched only on the camera thread)
        val rr = rawReader
        val want = if (rr != null) extra.coerceIn(0, MAX_TRAILING) else 0
        val trailing = ArrayList<Image>()
        val trailingDone = CompletableDeferred<Unit>()
        // Burst (docs/50 C1): start time of the last kept frame; a trailing frame needs extraIntervalNs after it (camera thread)
        var lastKept = 0L
        fun stopRaw() {  // camera thread: viewfinder without raw, so that the camera stream does not wait for free raw buffers
            zslRunning = false
            // Also runs in the ImageReader listener: after close(), startRepeating throws on the closed device
            if (!closed) runCatching { startRepeating(s, dev, preview.surface) }
            trailingDone.complete(Unit)
        }
        val taken = withContext(handlerDispatcher) {
            if (want > 0) {
                rr!!.setListener({ ir, m ->
                    if (trailing.size < want) {
                        // All buffers occupied: frame stays in the queue until ring frames are written
                        runCatching { ir.acquireNextImage() }.getOrNull()?.let { img ->
                            if (extraIntervalNs > 0 && img.timestamp - lastKept < extraIntervalNs) {
                                img.close()
                                return@let
                            }
                            lastKept = img.timestamp
                            noteModule(img.timestamp, m)
                            if (trailing.isEmpty()) protectTs = img.timestamp
                            trailing.add(img)
                            if (trailing.size >= want) stopRaw()
                        }
                    }
                }, handler)
            } else {
                stopRaw()
            }
            synchronized(ring) {
                val all = ring.toList()
                // Empty the ring buffer immediately and close unselected frames (below): Otherwise they stay around while the
                // raw stream is paused and a series triggered shortly after takes them along as stale frames without
                // capture data.
                ring.clear()
                val pick = BurstPick.pick(all.map { it.timestamp }, count, ringFrom, ::moduleOf)
                if (pick.otherModule > 0) android.util.Log.w("nlg.camera", "Series: ${pick.otherModule} frames of another module discarded")
                val keep = pick.keep.toSet()
                all.forEachIndexed { k, img -> if (k !in keep) img.close() }
                val same = pick.keep.map { all[it] }
                lastKept = same.maxOfOrNull { it.timestamp } ?: 0L
                // Take the capture data in the same step: If the camera thread stalls afterwards, new
                // viewfinder frames would otherwise evict the entries before they are read
                same to same.map { results[it.timestamp] }
            }
        }.let { (images, res0) -> withResults(images, res0) }
        taken.count { it.second == null }.takeIf { it > 0 }?.let {
            android.util.Log.w("nlg.camera", "Series: $it of ${taken.size} frames without capture data are discarded " +
                "(${taken.map { (img, res) -> "${img.timestamp}${if (res == null) "✗" else ""}" }}, data until ${results.lastTimestamp()})")
        }
        // Focus per frame (trigger frame last): if the lens is still moving or the AF is searching, the image becomes soft
        android.util.Log.i("nlg.camera", "Series focus: " + taken.joinToString(" | ") { (_, res) -> res?.let { FocusInfo.of(it).toString() } ?: "no data" })
        val module = taken.lastOrNull()?.first?.let { moduleOf(it.timestamp) }
        var late: List<Pair<Image, TotalCaptureResult?>> = emptyList()
        try {
            // DNG writing (≈ 25 MB per image) not on the caller thread (often main): otherwise the UI stalls
            // (docs/38 §13). Images are also closed on abort in the finally.
            // Write and release ring frames first: the trailing frames need their buffers
            val shots = withContext(Dispatchers.IO) {
                dir.mkdirs()
                taken.mapIndexedNotNull { k, (img, res) ->
                    try {
                        res?.let { write(File(dir, "frame$k.dng"), img, it, orientation, location) }
                    } finally {
                        img.close()
                    }
                }
            }
            if (want > 0) {
                val frameMs = (lastExposureNs / 1_000_000).coerceIn(33L, 250L)
                withTimeoutOrNull(want * (frameMs + extraIntervalNs / 1_000_000) + TRAILING_SLACK_MS) { trailingDone.await() }
                // After close() the ended camera thread rejects the block and aborts: then continue without trailing
                // frames, the ring frames already written remain the photo (cleanup in the finally)
                val none = emptyList<Image>() to emptyList<TotalCaptureResult?>()
                val got = if (closed) none else try { withContext(handlerDispatcher) {
                    if (!trailingDone.isCompleted) stopRaw()
                    rr!!.setListener({ ir, m -> keepInRing(ir, m) }, handler)
                    val list = trailing.toList()
                    trailing.clear()
                    // Only frames from the trigger frame's module
                    val (same, other) = list.partition { moduleOf(it.timestamp) == module }
                    other.forEach { it.close() }
                    same to same.map { results[it.timestamp] }
                } } catch (e: kotlinx.coroutines.CancellationException) {
                    if (!closed) throw e
                    none
                }
                late = withResults(got.first, got.second)
                // Only frames with capture data go into the photo; the rest are not written below
                val dropped = late.count { it.second == null }
                android.util.Log.i("nlg.camera", "Series: ${shots.size} from the ring buffer, ${late.size - dropped} trailing" +
                    (if (dropped > 0) ", $dropped discarded (capture data not there after $RESULT_WAIT_MS ms)" else "") +
                    " (wanted $want)")
            }
            // Trailing frames first: the last frame of the list stays the trigger frame (reference for the merge)
            val after = withContext(Dispatchers.IO) {
                late.mapIndexedNotNull { k, (img, res) ->
                    res?.let { write(File(dir, "late$k.dng"), img, it, orientation, location) }
                }
            }
            return after + shots
        } finally {
            taken.forEach { it.first.close() }
            late.forEach { it.first.close() }
            afterCapture {
                protectTs = Long.MAX_VALUE
                if (want > 0) {
                    rr!!.setListener({ ir, m -> keepInRing(ir, m) }, handler)
                    trailing.forEach { it.close() }
                    trailing.clear()
                }
                if (session === s) {
                    // Frames that still came into the ring during the series are stale: empty the ring, new ones only from the new request
                    synchronized(ring) {
                        ring.forEach { it.close() }
                        ring.clear()
                    }
                    ringFrom = Long.MAX_VALUE
                    zslRunning = true
                    startRepeating(s, dev, preview.surface)
                }
            }
        }
    }

    /**
     * [captureBurstImpl] as a running capture (see [capturing]). [extraIntervalNs] > 0: the [extra] trailing frames are
     * spaced at least this far apart in time, starting from the newest ring frame (burst modes, docs/50 C1).
     */
    suspend fun captureBurst(dir: File, orientation: Int, count: Int, location: android.location.Location? = null,
                             extra: Int = 0, extraIntervalNs: Long = 0L): List<Shot> =
        capturing { captureBurstImpl(dir, orientation, count, location, extra, extraIntervalNs) }

    /** [captureBracketImpl] as a running capture. */
    suspend fun captureBracket(dir: File, orientation: Int, evs: List<Double>, location: android.location.Location? = null): List<Shot> =
        capturing { captureBracketImpl(dir, orientation, evs, location) }

    /** [captureLongImpl] as a running capture. */
    suspend fun captureLong(file: File, orientation: Int, durationNs: Long, maxFrameNs: Long = 33_333_333L,
                            location: android.location.Location? = null,
                            onRef: (File) -> Unit,
                            onFrame: (java.nio.ByteBuffer, Int, Int, Int, FloatArray, Float) -> Unit): LongShot =
        capturing { captureLongImpl(file, orientation, durationNs, maxFrameNs, location, onRef, onFrame) }

    /** [captureDngImpl] as a running capture. */
    suspend fun captureDng(file: File, orientation: Int, location: android.location.Location? = null): Shot =
        capturing { captureDngImpl(file, orientation, location) }

    /** Counts [block] as a running capture; after the last one releases what a close() deferred in the meantime. */
    private suspend fun <T> capturing(block: suspend () -> T): T {
        synchronized(threadLock) {
            check(!closed) { "camera closed" }
            captures++
        }
        try {
            return block()
        } finally {
            val release = synchronized(threadLock) { --captures == 0 && releasePending.also { releasePending = false } }
            if (release) releaseReaders()
        }
    }

    /**
     * Cleanup of a capture on the camera thread, never aborted: If it ran after close() on the ended thread,
     * the HandlerContext aborted the capture and the abort exception replaced its finished result (photo deleted,
     * without notice). After close() directly here; the blocks restart the continuous request only if the session is unchanged.
     */
    private suspend fun afterCapture(block: () -> Unit) {
        val run = { runCatching(block).onFailure { android.util.Log.w("nlg.camera", "Cleanup after the capture", it) }; Unit }
        if (closed) { run(); return }
        try {
            withContext(kotlinx.coroutines.NonCancellable + handlerDispatcher) { run() }
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            // close() came in between: the ended camera thread accepts nothing anymore, so cleanup here
            if (closed) run() else throw e
        }
    }

    /** The image often comes before its capture data: wait briefly for the missing ones (at most 0.5 s). */
    private suspend fun withResults(images: List<Image>, res0: List<TotalCaptureResult?>): List<Pair<Image, TotalCaptureResult?>> {
        // Register missing ones as waiters: [ResultsByTimestamp.put] passes them on directly on arrival. Only looking
        // afterwards is not enough, there newer viewfinder frames evict the entries when the camera thread stalls.
        val missing = images.indices.filter { res0[it] == null }
        val got = results.awaitAll(missing.map { images[it].timestamp }, RESULT_WAIT_MS)
        val late = missing.zip(got).toMap()
        return images.mapIndexed { k, img -> img to (res0[k] ?: late[k]) }
    }

    private fun write(file: File, img: Image, res: TotalCaptureResult, orientation: Int,
                      location: android.location.Location?): Shot {
        writeDng(file, img, res, orientation, location)
        val (ratio, module) = shotZoom(res, img.timestamp)
        return Shot(file, img.width, img.height, img.timestamp, res.get(CaptureResult.SENSOR_EXPOSURE_TIME),
            res.get(CaptureResult.SENSOR_SENSITIVITY), ratio, module, FocusInfo.of(res))
    }

    private val handlerDispatcher = handler.asCoroutineDispatcher()

    /** Exposure bracket complete: all [count] capture data there and for each a raw image with the same timestamp. */
    private fun bracketComplete(images: Collection<Image>, results: Map<Long, TotalCaptureResult>, count: Int): Boolean =
        results.size >= count && results.keys.all { ts -> images.any { it.timestamp == ts } }

    private fun writeDng(file: File, img: Image, res: TotalCaptureResult, orientation: Int,
                         location: android.location.Location? = null) {
        android.os.Trace.beginSection("nlg.dng")
        try {
            writeDngTraced(file, img, res, orientation, location)
        } finally {
            android.os.Trace.endSection()
        }
    }

    private fun writeDngTraced(file: File, img: Image, res: TotalCaptureResult, orientation: Int,
                               location: android.location.Location?) {
        file.parentFile?.mkdirs()
        val viaCreator = runCatching {
            DngCreator(charsOf(img.timestamp), resultOf(res, img.timestamp)).use { dng ->  // module of the raw (docs/29)
                dng.setOrientation(orientation)
                location?.let { dng.setLocation(it) }  // EXIF GPS in the DNG (09 §3.5)
                FileOutputStream(file).use { out -> dng.writeImage(out, img) }
            }
        }
        viaCreator.exceptionOrNull()?.let {
            // Incomplete capture data (e.g. emulator): own minimal DNG
            android.util.Log.w("nlg.camera", "DngCreator: ${it.message}; writing minimal DNG")
            SimpleDng.write(file, img, charsOf(img.timestamp), resultOf(res, img.timestamp), orientation)
        }
    }

    /**
     * Exposure bracket (docs/16 M2, M3): one raw frame with fixed time per EV in [evs], relative to the exposure of the
     * auto mode in the last frame (time first, ISO only if the time hits its limit). The DNGs go to
     * [dir] (frame_b0.dng …), in the order of [evs]. The ring buffer pauses meanwhile.
     * After a timeout only the frames present come; the file name carries the index in evs.
     */
    private suspend fun captureBracketImpl(dir: File, orientation: Int, evs: List<Double>, location: android.location.Location? = null): List<Shot> {
        check(canBracket) { "camera cannot capture a bracket" }
        val s = session ?: throw IllegalStateException("camera not started")
        val dev = device ?: throw IllegalStateException("camera not started")
        val rr = rawReader ?: throw IllegalStateException("camera has no RAW output")
        val preview = reader ?: throw IllegalStateException("camera not started")
        val baseT = lastExposureNs.takeIf { it > 0 } ?: 10_000_000L
        val baseIso = lastIso.takeIf { it > 0 } ?: 100
        val tr = exposureRange!!
        val ir = isoRange!!
        val wasRing = zslRunning
        val images = ArrayDeque<Image>()
        val results = LinkedHashMap<Long, TotalCaptureResult>()
        val done = CompletableDeferred<Unit>()
        val resultsDone = CompletableDeferred<Unit>()
        var failed = 0  // failed frames of the bracket (only on the camera thread)
        // Setup inside the try: if it throws, the finally still restores listener and ring buffer
        try {
            withContext(handlerDispatcher) {
                zslRunning = false
                startRepeating(s, dev, preview.surface)
                synchronized(ring) {  // empty the ring buffer: the bracket needs its buffers
                    ring.forEach { it.close() }
                    ring.clear()
                }
                // Frames of the series that are still on their way also arrive here: keep only the newest evs.size (the
                // bracket comes last), release older ones immediately, otherwise all buffers of the raw output are occupied.
                rr.setListener({ r, module ->
                    runCatching { r.acquireNextImage() }
                        .onFailure { android.util.Log.w("nlg.camera", "Bracket: image not retrievable (${images.size} open)", it) }
                        .getOrNull()?.let { img ->
                        noteModule(img.timestamp, module)
                        images.addLast(img)
                        while (images.size > evs.size) images.removeFirst().close()
                        if (bracketComplete(images, results, evs.size - failed)) done.complete(Unit)
                    }
                }, handler)
                val requests = evs.mapIndexed { k, ev ->
                    var t = (baseT * 2.0.pow(ev)).toLong()
                    var iso = baseIso
                    if (t > tr.upper) { iso = (iso * t.toDouble() / tr.upper).toInt(); t = tr.upper }
                    if (t < tr.lower) { iso = (iso * t.toDouble() / tr.lower).toInt(); t = tr.lower }
                    iso = iso.coerceIn(ir.lower, ir.upper)
                    // Only the raw target: frames with −4 … +2 EV do not belong in the viewfinder. It keeps
                    // the last image for that time instead of briefly flashing dark or bright (docs/22 §6).
                    fixedExposure(dev, CameraDevice.TEMPLATE_STILL_CAPTURE, t, iso, rr.surface).apply {
                        setTag(k)  // index in evs, determines the file name frame_b<index>.dng
                    }.build()
                }
                s.captureBurst(requests, object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, r: TotalCaptureResult) {
                        r.get(CaptureResult.SENSOR_TIMESTAMP)?.let { results[it] = r }
                        // No report to the viewfinder: It does not show these frames, and a frame without its own data
                        // would otherwise take the bracket's exposure as a fallback
                        if (results.size + failed >= evs.size) resultsDone.complete(Unit)
                        if (bracketComplete(images, results, evs.size - failed)) done.complete(Unit)
                    }
                    // A failed frame does not abort the bracket: Capture falls back to the 0 EV frame
                    override fun onCaptureFailed(session: CameraCaptureSession, request: CaptureRequest, failure: CaptureFailure) {
                        failed++
                        android.util.Log.w("nlg.camera", "Bracket: frame ${request.tag} failed (reason ${failure.reason})")
                        if (results.size + failed >= evs.size) resultsDone.complete(Unit)
                        if (bracketComplete(images, results, evs.size - failed)) done.complete(Unit)
                    }
                    override fun onCaptureBufferLost(session: CameraCaptureSession, request: CaptureRequest,
                                                     target: android.view.Surface, frameNumber: Long) {
                        android.util.Log.w("nlg.camera", "Bracket: buffer lost (frame $frameNumber, raw ${target == rr.surface})")
                    }
                    override fun onCaptureSequenceAborted(session: CameraCaptureSession, sequenceId: Int) {
                        android.util.Log.w("nlg.camera", "Bracket: aborted")
                    }
                }, handler)
            }
            // First wait for the capture data of all frames (at most 10 s), afterwards at most 1 s more
            // for the raw images. On the Pixel they did not arrive with fast photo sequences; before: the full 10 s wait.
            val complete = withTimeoutOrNull(CAPTURE_TIMEOUT_MS) {
                resultsDone.await()
                withTimeoutOrNull(BRACKET_IMAGE_WAIT_MS) { done.await() } != null
            } == true
            if (!complete) {
                val state = withContext(handlerDispatcher) {
                    "Images ${images.map { it.timestamp }}, capture data ${results.keys}"
                }
                // Only log the timeout: the frames present are delivered anyway
                android.util.Log.e("nlg.camera", "Bracket incomplete: $state")
            }
            val pairs = withContext(handlerDispatcher) {
                images.toList().map { it to results[it.timestamp] }
            }
            // DNG writing not on the caller thread (docs/38 §13); the images are closed by the finally below
            return withContext(Dispatchers.IO) {
                dir.mkdirs()
                pairs.mapIndexedNotNull { k, (img, res) ->
                    if (res == null) return@mapIndexedNotNull null
                    write(File(dir, "frame_b${res.request.tag as? Int ?: k}.dng"), img, res, orientation, location)
                }
            }
        } finally {
            afterCapture {
                images.forEach { runCatching { it.close() } }
                images.clear()
                restoreRing(s, dev, preview, rr, wasRing)
            }
        }
    }

    /** Result of a long exposure: first frame as DNG, number of processed frames, time per frame. */
    data class LongShot(val ref: Shot, val frames: Int, val frameNs: Long, val iso: Int, val spanNs: Long)

    /**
     * Long exposure (docs/25): repeated raw frames with fixed exposure (time of the auto mode, at most
     * [maxFrameNs]) until [durationNs] of sensor time has passed. The first frame comes as DNG to [file] and goes to
     * [onRef]; every further one goes as a buffer to [onFrame] (buffer, width, height, row stride in pixels, black level
     * 2 × 2, white level), on its own thread. If [onFrame] is still busy, a frame is discarded.
     */
    private suspend fun captureLongImpl(file: File, orientation: Int, durationNs: Long, maxFrameNs: Long = 33_333_333L,
                            location: android.location.Location? = null,
                            onRef: (File) -> Unit,
                            onFrame: (java.nio.ByteBuffer, Int, Int, Int, FloatArray, Float) -> Unit): LongShot {
        check(canBracket) { "camera cannot capture with fixed exposure" }
        val s = session ?: throw IllegalStateException("camera not started")
        val dev = device ?: throw IllegalStateException("camera not started")
        val rr = rawReader ?: throw IllegalStateException("camera has no RAW output")
        val preview = reader ?: throw IllegalStateException("camera not started")
        val baseT = lastExposureNs.takeIf { it > 0 } ?: 10_000_000L
        val baseIso = lastIso.takeIf { it > 0 } ?: 100
        val tr = exposureRange!!
        val ir = isoRange!!
        val t = minOf(baseT, maxFrameNs).coerceIn(tr.lower, tr.upper)
        val iso = (baseIso * baseT.toDouble() / t).toInt().coerceIn(ir.lower, ir.upper)
        val wasRing = zslRunning
        val results = ResultsByTimestamp<TotalCaptureResult>(LONG_RESULTS_MAX)
        val latest = java.util.concurrent.atomic.AtomicReference<TotalCaptureResult?>(null)
        val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
        val busy = java.util.concurrent.atomic.AtomicBoolean(false)
        val done = CompletableDeferred<Unit>()
        var firstTs = 0L
        var lastTs = 0L
        var frames = 0
        var ref: Shot? = null
        fun whiteOf(r: TotalCaptureResult?): Float =
            (r?.get(CaptureResult.SENSOR_DYNAMIC_WHITE_LEVEL) ?: whiteLevel).toFloat()

        // Module of the first accepted frame: frames of other physical modules (smaller resolution) are discarded
        var longModule: String? = null
        var moduleKnown = false
        // Setup inside the try: if it throws, the finally still restores the ring buffer and ends the worker
        try {
            withContext(handlerDispatcher) {
                zslRunning = false
                synchronized(ring) {
                    ring.forEach { it.close() }
                    ring.clear()
                }
                rr.setListener({ r, module ->
                    val img = runCatching { r.acquireNextImage() }.getOrNull() ?: return@setListener
                    if (moduleKnown && module != longModule) { img.close(); return@setListener }
                    if (done.isCompleted || !busy.compareAndSet(false, true)) { img.close(); return@setListener }
                    if (!moduleKnown) { longModule = module; moduleKnown = true }
                    noteModule(img.timestamp, module)
                    try { worker.execute {
                        try {
                            val ts = img.timestamp
                            // Only the reference (DNG with all capture data) waits for its result. Following frames take the
                            // newest: exposure and ISO are fixed, black and white level do not change from frame to frame.
                            val res = if (ref == null) results.awaitBlocking(ts, LONG_REF_WAIT_MS)
                                      else results[ts] ?: latest.get()
                            if (ref == null) {
                                if (res == null) return@execute
                                ref = write(file, img, res, orientation, location)
                                onRef(file)
                                firstTs = ts
                            } else {
                                val plane = img.planes[0]
                                onFrame(plane.buffer, img.width, img.height, plane.rowStride / 2, blackOf(res, charsOf(ts)), whiteOf(res))
                            }
                            frames++
                            lastTs = ts
                            if (ts - firstTs >= durationNs) done.complete(Unit)
                        } catch (e: Throwable) {
                            done.completeExceptionally(e)
                        } finally {
                            img.close()
                            busy.set(false)
                        }
                    } } catch (e: java.util.concurrent.RejectedExecutionException) {  // worker already ended (abort)
                        img.close()
                        busy.set(false)
                    }
                }, handler)
                val request = fixedExposure(dev, CameraDevice.TEMPLATE_PREVIEW, t, iso, rr.surface, preview.surface).build()
                s.setRepeatingRequest(request, object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureStarted(session: CameraCaptureSession, request: CaptureRequest, timestamp: Long,
                                                  frameNumber: Long) {
                        repeatingCallback.onCaptureStarted(session, request, timestamp, frameNumber)  // early report
                    }
                    override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, r: TotalCaptureResult) {
                        r.get(CaptureResult.SENSOR_TIMESTAMP)?.let { results.put(it, r) }
                        latest.set(r)
                        repeatingCallback.onCaptureCompleted(session, request, r)  // exposure per frame for the viewfinder
                    }
                }, handler)
                longRunning = true  // only with the request running; the finally below resets it
            }
            // After close() no frames come anymore: do not wait until the time limit, but finish with the frames so far.
            // Capture stacks them to completion, the photo is not lost.
            withTimeoutOrNull(durationNs / 1_000_000 + CAPTURE_TIMEOUT_MS) {
                while (!done.isCompleted && !closed) kotlinx.coroutines.delay(LONG_CLOSED_POLL_MS)
            } ?: throw IllegalStateException("long exposure timed out after $frames frames")
            if (done.isCompleted) done.await()  // throws the worker's error
            else android.util.Log.w("nlg.camera", "Long exposure: camera closed after $frames frames")
            worker.shutdown()
            withContext(Dispatchers.IO) { worker.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS) }  // do not block on main
            return LongShot(ref ?: error("no reference frame"), frames, t, iso, lastTs - firstTs)
        } finally {
            // First no new frames to the worker, then wait for it: Otherwise nativeStackAdd was still running while
            // Capture already closed the stack (access to freed memory on abort, audit 2026-11-24).
            afterCapture { rr.setListener({ r, _ -> runCatching { r.acquireNextImage()?.close() } }, handler) }
            worker.shutdownNow()
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                worker.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS)
            }
            longRunning = false
            afterCapture { restoreRing(s, dev, preview, rr, wasRing) }
        }
    }

    /** Request with fixed exposure (time [t], [iso]) onto [targets], without gain after the raw. */
    private fun fixedExposure(dev: CameraDevice, template: Int, t: Long, iso: Int, vararg targets: Surface): CaptureRequest.Builder =
        dev.createCaptureRequest(template).apply {
            targets.forEach(::addTarget)
            controls(this)
            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            set(CaptureRequest.SENSOR_EXPOSURE_TIME, t)
            set(CaptureRequest.SENSOR_SENSITIVITY, iso)
            set(CaptureRequest.SENSOR_FRAME_DURATION, t)
            if (CaptureRequest.CONTROL_POST_RAW_SENSITIVITY_BOOST in characteristics.availableCaptureRequestKeys) {
                set(CaptureRequest.CONTROL_POST_RAW_SENSITIVITY_BOOST, 100)
            }
        }

    /** Camera thread: ring buffer and continuous request as before the capture, restart only if the session is unchanged. */
    private fun restoreRing(s: CameraCaptureSession, dev: CameraDevice, preview: ImageReader, rr: RawOutput, wasRing: Boolean) {
        rr.setListener(if (wasRing) { r, m -> keepInRing(r, m) } else null, handler)
        if (session === s) {
            // Late frames of the capture (±EV, fixed time) are stale: the ring accepts only frames of the new request
            if (wasRing) ringFrom = Long.MAX_VALUE
            zslRunning = wasRing
            startRepeating(s, dev, preview.surface)
        }
    }

    /**
     * A single raw frame as DNG (DngCreator with characteristics and capture data) to [file]. [orientation] is the
     * EXIF value that makes the image upright. The viewfinder keeps running.
     */
    private suspend fun captureDngImpl(file: File, orientation: Int, location: android.location.Location? = null): Shot {
        val s = session ?: throw IllegalStateException("camera not started")
        val dev = device ?: throw IllegalStateException("camera not started")
        val rr = rawReader ?: throw IllegalStateException("camera has no RAW output")
        val preview = reader ?: throw IllegalStateException("camera not started")
        val image = CompletableDeferred<Image>()
        val result = CompletableDeferred<TotalCaptureResult>()
        // Camera thread only: the image of this request is the one with the sensor timestamp from onCaptureStarted. Another
        // one (e.g. late from a timed-out earlier capture) would otherwise be written with this request's capture data.
        var wantTs = -1L
        val early = ArrayList<Image>()  // arrived before onCaptureStarted
        fun offer(img: Image) {
            if (wantTs < 0 && !image.isCompleted) {
                early.add(img)
                if (early.size > DNG_EARLY_MAX) early.removeAt(0).close()
            } else if (img.timestamp != wantTs || !image.complete(img)) {
                img.close()
            }
        }
        fun dropEarly() {
            early.forEach { runCatching { it.close() } }
            early.clear()
        }
        rr.setListener({ ir, module ->
            runCatching { ir.acquireNextImage() }.getOrNull()?.let { noteModule(it.timestamp, module); offer(it) }
        }, handler)
        val request = dev.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
            addTarget(rr.surface)
            addTarget(preview.surface)
            controls(this)
            // DngCreator needs the gain after the raw (BaselineExposure); 100 = none
            if (CaptureRequest.CONTROL_POST_RAW_SENSITIVITY_BOOST in characteristics.availableCaptureRequestKeys) {
                set(CaptureRequest.CONTROL_POST_RAW_SENSITIVITY_BOOST, 100)
            }
        }.build()
        s.capture(request, object : CameraCaptureSession.CaptureCallback() {
            // The frame also goes to the viewfinder: report its exposure as with the continuous request (docs/22 §6)
            override fun onCaptureStarted(session: CameraCaptureSession, request: CaptureRequest, timestamp: Long,
                                          frameNumber: Long) {
                wantTs = timestamp
                val waiting = early.toList()
                early.clear()
                waiting.forEach(::offer)
                exposureStarted(request, timestamp, frameNumber)
            }
            override fun onCaptureProgressed(session: CameraCaptureSession, request: CaptureRequest,
                                             partialResult: CaptureResult) = exposureProgressed(request, partialResult)
            override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, r: TotalCaptureResult) {
                reportExposure(r)
                result.complete(r)
            }
            override fun onCaptureFailed(session: CameraCaptureSession, request: CaptureRequest, failure: CaptureFailure) {
                val e = IllegalStateException("capture failed: reason ${failure.reason}")
                result.completeExceptionally(e)
                image.completeExceptionally(e)  // otherwise the capture would wait 10 s for an image that never comes
                dropEarly()
            }
        }, handler)
        // After a timeout complete the Deferred: A late image is then closed in the listener,
        // instead of occupying a raw buffer permanently (audit 2026-11-24)
        val img = try {
            withTimeout(CAPTURE_TIMEOUT_MS) { image.await() }
        } catch (t: Throwable) {
            image.completeExceptionally(t)
            handler.post { dropEarly() }  // early list belongs to the camera thread
            throw t
        }
        try {
            val res = withTimeout(CAPTURE_TIMEOUT_MS) { result.await() }
            withContext(Dispatchers.IO) { writeDng(file, img, res, orientation, location) }  // not on main (docs/38 §13)
            val (ratio, module) = shotZoom(res, img.timestamp)
            android.util.Log.i("nlg.camera", "Single frame focus: ${FocusInfo.of(res)}")
            return Shot(file, img.width, img.height, img.timestamp, res.get(CaptureResult.SENSOR_EXPOSURE_TIME),
                res.get(CaptureResult.SENSOR_SENSITIVITY), ratio, module, FocusInfo.of(res))
        } finally {
            img.close()
        }
    }

    /**
     * Frame rate of the viewfinder (docs/07 §9): 30 when operating, 15 when the viewfinder is at rest. Chooses the matching range
     * that the camera offers (at most fps, fixed if possible).
     */
    fun setFrameRate(fps: Int) {
        if (fps == targetFps) return
        targetFps = fps
        handler.post { restart() }
    }

    private fun startRepeating(s: CameraCaptureSession, dev: CameraDevice, target: Surface) {
        val request = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
            addTarget(target)
            if (zslRunning) rawReader?.let { addTarget(it.surface); setTag(RING_TAG) }  // ring buffer
            controls(this)
            fpsRange(targetFps, dark)?.let { set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
        }.build()
        // Always with feedback: time and ISO of each frame determine whether the frame rate range switches (dark)
        s.setRepeatingRequest(request, repeatingCallback, handler)
        requestChanges++
    }

    private fun fpsRange(fps: Int, dark: Boolean = false): Range<Int>? {
        val ranges = characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES) ?: return null
        return FpsChoice.choose(ranges.map { it.lower to it.upper }, fps, dark)?.let { Range(it.first, it.second) }
    }

    override fun close() {
        synchronized(threadLock) { closed = true }  // from here nothing more to the camera thread (executor)
        sampling.shutdown()
        zslRunning = false
        runCatching { session?.close() }
        runCatching { device?.close() }
        session = null
        device = null
        thread.quitSafely()
        previewThread.quitSafely()
        // After close() no frame may arrive anymore (the receiver releases its resources afterwards)
        if (Thread.currentThread() !== thread) thread.join(2_000)
        if (Thread.currentThread() !== previewThread) previewThread.join(2_000)
        // Release ring images and ImageReader only after closing session and device and after the end of the
        // camera threads (quitSafely + join), otherwise statsOf accesses a closed reader
        // (SIGSEGV). If a capture is still running, its end releases (capturing).
        val now = synchronized(threadLock) { if (captures > 0) { releasePending = true; false } else true }
        if (now) releaseReaders()
    }

    private fun releaseReaders() {
        synchronized(ring) {
            ring.forEach { runCatching { it.close() } }
            ring.clear()
        }
        runCatching { reader?.close() }
        runCatching { rawReader?.close() }
        reader = null
        rawReader = null
    }

    @SuppressLint("MissingPermission")
    private suspend fun openDevice(id: String): CameraDevice = suspendCancellableCoroutine { cont ->
        manager.openCamera(id, executor, object : CameraDevice.StateCallback() {
            // Aborted (camera switch, home): close the device that is already open, otherwise it stays open
            override fun onOpened(camera: CameraDevice) = cont.resume(camera) { _ -> camera.close() }
            override fun onDisconnected(camera: CameraDevice) = lost(camera, "camera $id disconnected")
            override fun onError(camera: CameraDevice, error: Int) = lost(camera, "camera $id: error $error")

            // start() fails on opening; later (device was already running) it was closed silently, the viewfinder froze: now [onLost]
            private fun lost(camera: CameraDevice, why: String) {
                camera.close()
                if (cont.isActive) cont.resumeWithException(IllegalStateException(why))
                else if (!closed) onLost?.invoke(why)
            }
        })
    }

    private suspend fun createSession(dev: CameraDevice, outputs: List<OutputConfiguration>): CameraCaptureSession =
        suspendCancellableCoroutine { cont ->
            val config = SessionConfiguration(
                SessionConfiguration.SESSION_REGULAR,
                outputs,
                executor,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) = cont.resume(session)
                    override fun onConfigureFailed(session: CameraCaptureSession) =
                        cont.resumeWithException(IllegalStateException("camera session could not be configured"))
                },
            )
            dev.createCaptureSession(config)
        }

    companion object {
        /** Identifier of the continuous request with raw target (ring buffer), see [ringFrom]. */
        private val RING_TAG = Any()
        private const val MAX_IMAGES = 4
        /** Edge length of the focus region in the center as a fraction of the shorter sensor side (circle ≈ 68 dp of ≈ 410 dp). */
        private const val CENTER_AF_SHARE = 0.16f
        /** Spacing of the raw grids for the camera calibration. */
        private const val CALIB_EVERY_MS = 1_000L
        /** Frames after the start from which the neutral color also applies without CONVERGED (at 30 fps ≈ 3 s). */
        private const val NEUTRAL_SETTLE_FRAMES = 90
        private const val RAW_IMAGES = 2
        /** Raw images that a single capture keeps until its onCaptureStarted names its timestamp. */
        private const val DNG_EARLY_MAX = 4
        /**
         * Raw buffers beyond ring + 2, for the exposure bracket (at most three frames): On switching, frames of the ring are still
         * on their way; without reserve the last frame of the bracket on the Pixel got no buffer anymore, the
         * capture data came, the raw image never (series with highlights, measured 2026-11-03). ≈ 25 MB per buffer.
         */
        private const val BRACKET_RAW_EXTRA = 3
        private const val CAPTURE_TIMEOUT_MS = 10_000L
        // Longest wait for the raw images of the exposure bracket once all capture data are present.
        private const val BRACKET_IMAGE_WAIT_MS = 1_000L
        private const val RESULTS_MAX = 64  // upper limit for capture data (≈ 2 s at 30 fps)
        private const val ZSL_WAIT_MS = 3_000L  // longest wait before the trigger until a frame in the ring buffer has its capture data
        /** At most this many trailing frames (long series at night); the ring buffer's come in addition. */
        const val MAX_TRAILING = 6
        private const val LONG_RESULTS_MAX = 64  // capture data of the long exposure (newest)
        private const val LONG_CLOSED_POLL_MS = 100L  // interval of the check for close() during the long exposure
        private const val LONG_REF_WAIT_MS = 100L  // longest wait of the long exposure's reference frame for its data
        private const val RING_FILL_SLACK_MS = 300L  // margin when waiting until the ring is filled for a series
        private const val RESULT_WAIT_MS = 500L  // longest wait for the missing capture data of the taken frames
        private const val TRAILING_SLACK_MS = 1_500L  // margin for writing the ring frames and for stalls
        private const val STATS_EVERY = 15  // ring buffer frames per statistics pass (at 30 fps ≈ 0.5 s)

        /** Rotation (clockwise) that makes the camera image upright for display (docs: Camera2 SENSOR_ORIENTATION). */
        fun displayRotation(camera: CameraCapabilities, deviceRotationDegrees: Int): Int =
            if (camera.facing == "front") (camera.sensorOrientation + deviceRotationDegrees) % 360
            else (camera.sensorOrientation - deviceRotationDegrees + 360) % 360
    }
}
