package app.nlg.core.camera

/** Width × height in pixels (own type, so that the logic can be tested without Android classes). */
data class PixelSize(val width: Int, val height: Int) {
    val pixels: Long get() = width.toLong() * height
    override fun toString() = "${width}×$height"
}

/**
 * Tiers per docs/04 §2: A = raw, manual, raw burst ≥ 10 fps; B = raw without fast burst; C = no raw.
 * Display texts are string resources in the UI module (feature/viewfinder), not here.
 */
enum class Tier { A, B, C }

/** What a camera can do for NLG. Read from CameraCharacteristics ([CameraProbe]). */
data class CameraCapabilities(
    val id: String,
    val facing: String,                    // back / front / external
    val hardwareLevel: String,             // LEGACY / LIMITED / FULL / LEVEL_3 / EXTERNAL
    val capabilities: Set<String>,         // RAW, MANUAL_SENSOR, BURST_CAPTURE, LOGICAL_MULTI_CAMERA, DEPTH_OUTPUT …
    val rawSizes: List<PixelSize>,
    val rawMinFrameDurationNs: Long?,      // at the largest raw size
    val privateSizes: List<PixelSize>,     // sizes for the viewfinder stream (PRIVATE)
    val yuvSizes: List<PixelSize>,
    val sensorOrientation: Int,
    val physicalCameraIds: List<String>,
    val sensor: SensorInfo,
    val lens: LensInfo,
    /** Zoom range (CONTROL_ZOOM_RATIO_RANGE, otherwise 1 … largest digital zoom); null = no zoom. */
    val zoomRange: Pair<Float, Float>? = null,
    /** Image field of the physical modules relative to the main camera (docs/14 §4.1), ID → level. */
    val moduleZoom: Map<String, Float> = emptyMap(),
    /** Zoom via CONTROL_ZOOM_RATIO (Android 11+); otherwise as a crop (SCALER_CROP_REGION). */
    val zoomRatioControl: Boolean = false,
    /** Autofocus present (mode AUTO, focus distance adjustable). */
    val hasAutoFocus: Boolean = false,
    /** Face detection of the camera (STATISTICS_FACE_DETECT_MODE, docs/18 §3.1): SIMPLE preferred, otherwise FULL; 0 = none. */
    val faceDetectMode: Int = 0,
) {
    val hasRaw: Boolean get() = "RAW" in capabilities && rawSizes.isNotEmpty()
    /** Levels of the zoom pill. */
    val zoomStops: List<Float> get() = ZoomStops.stops(moduleZoom.values, zoomRange)
    val rawBurstFps: Double? get() = rawMinFrameDurationNs?.takeIf { it > 0 }?.let { 1e9 / it }
}

data class SensorInfo(
    val activeArray: PixelSize?,
    val physicalSizeMm: Pair<Float, Float>?,
    val colorFilterArrangement: String?,   // RGGB, GRBG, …, MONO
    val whiteLevel: Int?,
    val blackLevelPattern: List<Int>?,
    val isoRange: Pair<Int, Int>?,
    val exposureRangeNs: Pair<Long, Long>?,
    val hasColorTransforms: Boolean,       // SENSOR_COLOR_TRANSFORM1/2 (for the color path without white balance, docs/04 §3)
    val hasForwardMatrices: Boolean,
    val referenceIlluminants: List<String>,
)

data class LensInfo(
    val focalLengthsMm: List<Float>,
    val apertures: List<Float>,
    val hasDistortionModel: Boolean,       // LENS_DISTORTION
    val hasIntrinsics: Boolean,            // LENS_INTRINSIC_CALIBRATION
    val minFocusDistanceDiopters: Float?,
)

object TierClassifier {
    /** Minimum frame rate for raw bursts at tier A (docs/04 §2). */
    const val MIN_RAW_BURST_FPS = 10.0

    fun classify(c: CameraCapabilities): Tier = when {
        !c.hasRaw -> Tier.C
        "MANUAL_SENSOR" in c.capabilities && "BURST_CAPTURE" in c.capabilities &&
            (c.rawBurstFps ?: 0.0) >= MIN_RAW_BURST_FPS -> Tier.A
        else -> Tier.B
    }

    /** Best tier across all cameras of the device (the device goes by its best rear camera). */
    fun deviceTier(cameras: List<CameraCapabilities>): Tier {
        val back = cameras.filter { it.facing == "back" }.ifEmpty { cameras }
        return back.map(::classify).minByOrNull { it.ordinal } ?: Tier.C
    }

    /** Viewfinder stream: largest size with at most maxPixels, preferably in the sensor's aspect ratio. */
    fun previewSize(c: CameraCapabilities, maxPixels: Long = 1920L * 1440L): PixelSize? {
        val sizes = c.privateSizes.ifEmpty { c.yuvSizes }
        val target = c.sensor.activeArray?.let { it.width.toDouble() / it.height } ?: (4.0 / 3.0)
        val fitting = sizes.filter { it.pixels <= maxPixels }
        val sameAspect = fitting.filter { kotlin.math.abs(it.width.toDouble() / it.height - target) < 0.02 }
        return (sameAspect.ifEmpty { fitting }).maxByOrNull { it.pixels }
    }
}
