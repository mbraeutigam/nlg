package app.nlg.feature.viewfinder

import android.hardware.camera2.CaptureResult
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.nlg.core.camera.CameraCapabilities
import app.nlg.core.camera.MeteringGeometry
import app.nlg.core.camera.ViewfinderCamera
import app.nlg.core.settings.AutoFocusMode
import app.nlg.feature.viewfinder.ViewfinderController.FocusPoint
import app.nlg.feature.viewfinder.ViewfinderController.FocusState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Focus in the viewfinder (docs/14 §4.1, docs/18): tapped point with lock, autofocus state and automatic
 * focus point on face and eye; the face is also the metering region of the camera's automatic mode. Reports from the camera
 * arrive on the camera thread and are evaluated on the main thread ([scope]). Camera and zoom belong to the
 * [ViewfinderController] and come in via the sources in the constructor.
 */
internal class FocusTracker(
    private val scope: CoroutineScope,
    private val cameraSource: () -> ViewfinderCamera?,
    private val infoSource: () -> CameraCapabilities?,
    private val zoomSource: () -> Float,
    private val activity: () -> Unit,
) {
    private val camera: ViewfinderCamera? get() = cameraSource()
    private val cameraInfo: CameraCapabilities? get() = infoSource()
    private val zoom: Float get() = zoomSource()

    /** Chosen point (tap); null = image center, the camera focuses continuously (focus circle there, docs/18). */
    var focusPoint by mutableStateOf<FocusPoint?>(null)
        private set
    var focusState by mutableStateOf(FocusState.SEARCHING)
        private set

    /**
     * Lock focus on the point (u, v) of the viewfinder image (short tap); [lockExposure] also meters and locks the
     * brightness there (long press). Both apply until release ([clearFocus]) or until the next tap.
     */
    fun focusAt(u: Float, v: Float, lockExposure: Boolean) {
        val info = cameraInfo ?: return
        val cam = camera ?: return
        val active = info.sensor.activeArray ?: return
        activity()
        val (x, y) = SensorMapping.of(info).point(u, v)
        dropAutoPoint()
        cam.focusAt(MeteringGeometry.region(x, y, active.width, active.height, if (info.zoomRatioControl) 1f else zoom), lockExposure)
        focusPoint = FocusPoint(u, v, lockExposure)
        lastAf = null
        focusState = if (info.hasAutoFocus) FocusState.SEARCHING else FocusState.FOCUSED
    }

    /** Release the lock or discard the focus point: continuous autofocus. */
    fun clearFocus() {
        if (focusPoint != null) camera?.resetFocus()
        focusPoint = null
        lastAf = null
    }

    // Automatic focus point (docs/18 §2.2–2.3)
    private val picker = AutoFocusPicker()

    /** Face currently being focused automatically (viewfinder coordinates); null = image center. */
    var autoPoint by mutableStateOf<ViewFace?>(null)
        private set

    /** Eye in the face [autoPoint] being focused on (docs/18 §7); null = face center. */
    var autoEye by mutableStateOf<ViewPoint?>(null)
        private set

    /** Visible crop (format mask) in the viewfinder image; faces outside do not count. */
    @Volatile var faceArea = ViewArea()

    @Volatile private var autoFocusMode = AutoFocusMode.FRONT_FACES

    /** Setting "Autofokus" (docs/18 §2.4): faces only in front (default), always or center only. */
    fun setAutoFocusMode(mode: AutoFocusMode) {
        if (mode == autoFocusMode) return
        autoFocusMode = mode
        camera?.setFaceDetect(faceDetectWanted)
        if (!facesForFocus) dropAutoPoint()
    }

    /** Faces determine the focus on the running camera (default: front camera only, battery). */
    val facesForFocus: Boolean
        get() = autoFocusMode.facesOn(cameraInfo?.facing)

    /** Face detection runs for the focus (setting). */
    val faceDetectWanted: Boolean
        get() = facesForFocus

    /** Faces from the camera (camera thread) → viewfinder coordinates → selection on the main thread. */
    fun onFaces(cam: ViewfinderCamera, faces: List<ViewfinderCamera.Face>) {
        val info = cam.camera
        val active = info.sensor.activeArray ?: return
        val (rotation, mirror) = SensorMapping.of(info)
        val crop = if (info.zoomRatioControl) 1f else zoom
        if (faces.isNotEmpty() && Log.isLoggable(TAG, Log.VERBOSE)) {
            Log.v(TAG, "Sensor ${active.width}×${active.height}, Drehung $rotation, gespiegelt $mirror, Zoom $zoom: " +
                faces.joinToString { f -> f.rect.joinToString(",") + " Augen " + f.eyes.joinToString(" ") { it.joinToString(",") } })
        }
        val view = faces.map { f ->
            val b = MeteringGeometry.sensorRectToView(f.rect, active.width, active.height, rotation, mirror, crop)
            val eyes = f.eyes.map { e ->
                MeteringGeometry.sensorPointToView(e[0], e[1], active.width, active.height, rotation, mirror, crop)
                    .let { (u, v) -> ViewPoint(u, v) }
            }
            ViewFace(b.u, b.v, b.width, b.height, f.score, f.id, eyes)
        }
        scope.launch { if (camera === cam && !facesInjected) applyFaces(view) }
    }

    /** Faces come from the test, not from the camera (its reports are then ignored). */
    @Volatile private var facesInjected = false

    /**
     * For tests: faces as from the camera, in viewfinder coordinates (main thread). From the first call on, the
     * viewfinder ignores the camera's faces so that their reports (empty in the emulator) do not disturb the test.
     */
    fun injectFaces(faces: List<ViewFace>) {
        facesInjected = true
        applyFaces(faces)
    }

    private fun applyFaces(faces: List<ViewFace>) {
        if (!facesForFocus || focusPoint != null) return  // tap and lock take precedence
        if (faces.size != lastFaceCount) {
            lastFaceCount = faces.size
            Log.d(TAG, "Gesichter: ${faces.size} ${faces.joinToString { "%.2f/%.2f (%d)".format(it.u, it.v, it.score) }}")
        }
        val changed = picker.update(faces, SystemClock.elapsedRealtime(), faceArea)
        if (Log.isLoggable(TAG, Log.VERBOSE)) {  // measuring the jitter: adb shell setprop log.tag.nlg.viewfinder VERBOSE
            fun f(x: Float) = "%.4f".format(java.util.Locale.ROOT, x)
            Log.v(TAG, "roh " + faces.joinToString { r -> "${r.id} ${f(r.u)} ${f(r.v)} ${f(r.width)} ${f(r.height)} " +
                r.eyes.joinToString(" ") { "${f(it.u)} ${f(it.v)}" } } +
                " | Kreis " + (picker.point?.let { "${f(it.u)} ${f(it.v)}" } ?: "-") +
                " Auge " + (picker.eye?.let { "${f(it.u)} ${f(it.v)}" } ?: "-"))
        }
        if (picker.point?.id != autoPoint?.id || (picker.eye == null) != (autoEye == null)) {
            Log.d(TAG, picker.point?.let { f ->
                picker.eye?.let { "Focus circle on the eye at %.2f/%.2f (face ${f.id})".format(it.u, it.v) }
                    ?: "Focus circle on the face ${f.id} at %.2f/%.2f".format(f.u, f.v)
            } ?: "Focus circle to the center")
        }
        if (picker.point != autoPoint) autoPoint = picker.point
        if (picker.eye != autoEye) autoEye = picker.eye
        if (changed) setCameraAutoRegion(picker.region, picker.regionEye, picker.eyeSpan)
    }

    /** For the log: number of faces reported last. */
    private var lastFaceCount = 0

    /**
     * Region for the camera around the face (edge length by the size of the face); null = center. With [eye] the
     * focus goes tight on the eye (edge ≈ eye distance), the exposure stays on the face (docs/18 §7).
     */
    private fun setCameraAutoRegion(face: ViewFace?, eye: ViewPoint? = null, eyeSpan: Float = 0f) {
        val cam = camera ?: return
        val info = cameraInfo ?: return
        val active = info.sensor.activeArray ?: return
        if (face == null) {
            cam.setAutoRegion(null)
            return
        }
        val mapping = SensorMapping.of(info)
        val crop = if (info.zoomRatioControl) 1f else zoom
        fun at(u: Float, v: Float, share: Float): IntArray {
            val (x, y) = mapping.point(u, v)
            return MeteringGeometry.region(x, y, active.width, active.height, crop, share)
        }
        val faceRegion = at(face.u, face.v, maxOf(face.width, face.height).coerceIn(0.06f, 0.4f))
        if (eye == null) cam.setAutoRegion(faceRegion)
        else cam.setAutoRegion(at(eye.u, eye.v, eyeSpan.coerceIn(0.03f, 0.15f)), exposure = faceRegion)
    }

    /**
     * Face as the metering region of development (docs/22): [x0, y0, x1, y1] in the viewfinder image, rotated into the sensor's orientation.
     * Only with the automatic face; a tapped point takes precedence (development then meters as before).
     */
    fun faceForMetering(info: CameraCapabilities): List<Double>? {
        if (focusPoint != null) return null
        val f = autoPoint ?: return null
        return SensorMapping.of(info).box(f.u, f.v, f.width, f.height).map { it.toDouble() }
    }

    /** Discard the automatic point (tap, camera changed, "Nur Mitte" (center only)). */
    fun dropAutoPoint() {
        picker.reset()
        autoPoint = null
        autoEye = null
        camera?.setAutoRegion(null)
    }

    /** Last reported AF state; only changes go to the UI (otherwise once per frame). */
    @Volatile private var lastAf: FocusState? = null

    fun onAfState(af: Int) {
        val s = when (af) {
            CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED, CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED -> FocusState.FOCUSED
            CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED, CaptureResult.CONTROL_AF_STATE_PASSIVE_UNFOCUSED -> FocusState.FAILED
            CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN, CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN -> FocusState.SEARCHING
            else -> return
        }
        if (s == lastAf) return
        lastAf = s
        if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "Fokus $s (AF $af), Korrektur ${camera?.exposureCompensationEv}")
        // Also without a tap: the focus circle in the center shows the continuous autofocus (docs/18 §2.1)
        scope.launch { if (cameraInfo?.hasAutoFocus == true) focusState = s }
    }

    /** Camera stops: point and automatic focus discarded (without a command to the camera). */
    fun resetOnStop() {
        focusPoint = null
        picker.reset()
        autoPoint = null
        autoEye = null
    }

    private companion object {
        const val TAG = "nlg.viewfinder"
    }
}
