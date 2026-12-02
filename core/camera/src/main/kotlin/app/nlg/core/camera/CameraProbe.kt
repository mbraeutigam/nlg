package app.nlg.core.camera

import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject

/**
 * Capabilities report (docs/12 M1): reads all cameras and assigns the device to a tier.
 * Runs without the camera permission, but then does not deliver all values (color matrices, focus distance): ask beforehand.
 */
class CameraProbe(private val context: Context) {
    private val manager = context.getSystemService(CameraManager::class.java)

    /**
     * All cameras that can be read; one that throws (unplugged, camera service restart) is left out. Cached per
     * process: read again only when the camera list or the camera permission changes (external camera, granted later).
     */
    fun cameras(): List<CameraCapabilities> {
        val ids = runCatching { manager.cameraIdList.toList() }.getOrElse { return emptyList() }
        val key = ids to (context.checkSelfPermission(android.Manifest.permission.CAMERA) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED)
        cache?.let { (k, list) -> if (k == key) return list }
        val list = ids.mapNotNull { runCatching { read(it) }.getOrNull() }
        // Only a complete read is kept: a camera that failed is tried again on the next call
        if (list.size == ids.size) cache = key to list
        return list
    }

    fun read(id: String): CameraCapabilities {
        val ch = manager.getCameraCharacteristics(id)
        val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        fun sizes(format: Int) = map?.getOutputSizes(format)?.map { PixelSize(it.width, it.height) }
            ?.sortedByDescending { it.pixels }.orEmpty()
        val raw = sizes(ImageFormat.RAW_SENSOR)
        val rawDuration = raw.firstOrNull()?.let {
            map?.getOutputMinFrameDuration(ImageFormat.RAW_SENSOR, android.util.Size(it.width, it.height))
        }
        val caps = ch.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.toList()?.mapNotNull(CAPABILITY_NAMES::get)?.toSet().orEmpty()
        val physical = ch.physicalCameraIds.toList()
        // Zoom (docs/14 §4.1): range and image field of the modules relative to the main camera (focal length / sensor width)
        val ratioRange = if (Build.VERSION.SDK_INT >= 30) ch.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) else null
        val maxDigital = ch.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f
        val zoomRange = ratioRange?.let { it.lower to it.upper } ?: (1f to maxDigital).takeIf { maxDigital > 1f }
        fun optic(c: CameraCharacteristics): ZoomStops.Optic? {
            val f = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: return null
            val w = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.width ?: return null
            return ZoomStops.Optic(f, w).takeIf { f > 0f && w > 0f }
        }
        val mainOptic = optic(ch)
        val moduleZoom = if (mainOptic == null) emptyMap() else physical.mapNotNull { pid ->
            runCatching { optic(manager.getCameraCharacteristics(pid)) }.getOrNull()?.let { pid to ZoomStops.ratio(mainOptic, it) }
        }.toMap()
        val afModes = ch.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)?.toList().orEmpty()
        val minFocus = ch.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f

        val sensor = SensorInfo(
            activeArray = ch.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)?.let { PixelSize(it.width(), it.height()) },
            physicalSizeMm = ch.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.let { it.width to it.height },
            colorFilterArrangement = ch.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT)?.let(CFA_NAMES::get),
            whiteLevel = ch.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL),
            blackLevelPattern = ch.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)?.let { p ->
                listOf(p.getOffsetForIndex(0, 0), p.getOffsetForIndex(1, 0), p.getOffsetForIndex(0, 1), p.getOffsetForIndex(1, 1))
            },
            isoRange = ch.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)?.let { it.lower to it.upper },
            exposureRangeNs = ch.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)?.let { it.lower to it.upper },
            hasColorTransforms = ch.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1) != null,
            hasForwardMatrices = ch.get(CameraCharacteristics.SENSOR_FORWARD_MATRIX1) != null,
            referenceIlluminants = listOfNotNull(
                ch.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1)?.let(ILLUMINANT_NAMES::get),
                ch.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT2)?.toInt()?.let(ILLUMINANT_NAMES::get),
            ),
        )
        val lens = LensInfo(
            focalLengthsMm = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.toList().orEmpty(),
            apertures = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.toList().orEmpty(),
            hasDistortionModel = ch.get(CameraCharacteristics.LENS_DISTORTION) != null,
            hasIntrinsics = ch.get(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION) != null,
            minFocusDistanceDiopters = ch.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE),
        )
        return CameraCapabilities(
            id = id,
            facing = when (ch.get(CameraCharacteristics.LENS_FACING)) {
                CameraMetadata.LENS_FACING_BACK -> "back"
                CameraMetadata.LENS_FACING_FRONT -> "front"
                else -> "external"
            },
            hardwareLevel = ch.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)?.let(LEVEL_NAMES::get) ?: "?",
            capabilities = caps,
            rawSizes = raw,
            rawMinFrameDurationNs = rawDuration?.takeIf { it > 0 },
            privateSizes = sizes(ImageFormat.PRIVATE),
            yuvSizes = sizes(ImageFormat.YUV_420_888),
            sensorOrientation = ch.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0,
            physicalCameraIds = physical,
            sensor = sensor,
            lens = lens,
            zoomRange = zoomRange,
            moduleZoom = moduleZoom,
            zoomRatioControl = ratioRange != null,
            hasAutoFocus = minFocus > 0f && CameraMetadata.CONTROL_AF_MODE_AUTO in afModes,
            faceDetectMode = faceDetectMode(ch),
        )
    }

    /** Report as JSON (for the device database, docs/04 §2). */
    fun reportJson(cameras: List<CameraCapabilities> = cameras()): String {
        val root = JSONObject()
        root.put("device", JSONObject().apply {
            put("manufacturer", Build.MANUFACTURER)
            put("model", Build.MODEL)
            put("device", Build.DEVICE)
            put("sdk", Build.VERSION.SDK_INT)
            put("release", Build.VERSION.RELEASE)
        })
        root.put("tier", TierClassifier.deviceTier(cameras).name)
        // Without the camera permission, Android withholds color matrices, focus distance etc. (getKeysNeedingPermission)
        root.put("cameraPermission", context.checkSelfPermission(android.Manifest.permission.CAMERA) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED)
        root.put("cameras", JSONArray().apply {
            cameras.forEach { c ->
                put(JSONObject().apply {
                    put("id", c.id)
                    put("facing", c.facing)
                    put("tier", TierClassifier.classify(c).name)
                    put("hardwareLevel", c.hardwareLevel)
                    put("capabilities", JSONArray(c.capabilities.sorted()))
                    put("rawSizes", JSONArray(c.rawSizes.map(PixelSize::toString)))
                    put("rawBurstFps", c.rawBurstFps ?: JSONObject.NULL)
                    put("previewSize", TierClassifier.previewSize(c)?.toString() ?: JSONObject.NULL)
                    put("sensorOrientation", c.sensorOrientation)
                    put("physicalCameraIds", JSONArray(c.physicalCameraIds))
                    put("zoomRange", c.zoomRange?.let { "${it.first}–${it.second}" } ?: JSONObject.NULL)
                    put("zoomStops", JSONArray(c.zoomStops.map(Float::toDouble)))
                    put("moduleZoom", JSONObject(c.moduleZoom.mapValues { it.value.toDouble() }))
                    put("autoFocus", c.hasAutoFocus)
                    put("faceDetect", when (c.faceDetectMode) {
                        CameraMetadata.STATISTICS_FACE_DETECT_MODE_SIMPLE -> "simple"
                        CameraMetadata.STATISTICS_FACE_DETECT_MODE_FULL -> "full"
                        else -> "none"
                    })
                    put("sensor", JSONObject().apply {
                        put("activeArray", c.sensor.activeArray?.toString() ?: JSONObject.NULL)
                        put("physicalSizeMm", c.sensor.physicalSizeMm?.let { "${it.first}×${it.second}" } ?: JSONObject.NULL)
                        put("cfa", c.sensor.colorFilterArrangement ?: JSONObject.NULL)
                        put("whiteLevel", c.sensor.whiteLevel ?: JSONObject.NULL)
                        put("blackLevelPattern", c.sensor.blackLevelPattern?.let(::JSONArray) ?: JSONObject.NULL)
                        put("isoRange", c.sensor.isoRange?.let { "${it.first}–${it.second}" } ?: JSONObject.NULL)
                        put("exposureRangeNs", c.sensor.exposureRangeNs?.let { "${it.first}–${it.second}" } ?: JSONObject.NULL)
                        put("colorTransforms", c.sensor.hasColorTransforms)
                        put("forwardMatrices", c.sensor.hasForwardMatrices)
                        put("referenceIlluminants", JSONArray(c.sensor.referenceIlluminants))
                    })
                    put("lens", JSONObject().apply {
                        put("focalLengthsMm", JSONArray(c.lens.focalLengthsMm.map(Float::toDouble)))
                        put("apertures", JSONArray(c.lens.apertures.map(Float::toDouble)))
                        put("distortionModel", c.lens.hasDistortionModel)
                        put("intrinsics", c.lens.hasIntrinsics)
                        put("minFocusDiopters", c.lens.minFocusDistanceDiopters?.toDouble() ?: JSONObject.NULL)
                    })
                })
            }
        })
        return root.toString(2)
    }

    companion object {
        /** Last complete result of [cameras] with its key (camera ids, camera permission). */
        @Volatile private var cache: Pair<Pair<List<String>, Boolean>, List<CameraCapabilities>>? = null
        private val CAPABILITY_NAMES = mapOf(
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE to "BACKWARD_COMPATIBLE",
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR to "MANUAL_SENSOR",
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING to "MANUAL_POST_PROCESSING",
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW to "RAW",
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_READ_SENSOR_SETTINGS to "READ_SENSOR_SETTINGS",
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BURST_CAPTURE to "BURST_CAPTURE",
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_DEPTH_OUTPUT to "DEPTH_OUTPUT",
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA to "LOGICAL_MULTI_CAMERA",
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MONOCHROME to "MONOCHROME",
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_YUV_REPROCESSING to "YUV_REPROCESSING",
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_PRIVATE_REPROCESSING to "PRIVATE_REPROCESSING",
        )
        private val LEVEL_NAMES = mapOf(
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY to "LEGACY",
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED to "LIMITED",
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_FULL to "FULL",
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_3 to "LEVEL_3",
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL to "EXTERNAL",
        )
        private val CFA_NAMES = mapOf(
            CameraMetadata.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGGB to "RGGB",
            CameraMetadata.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GRBG to "GRBG",
            CameraMetadata.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GBRG to "GBRG",
            CameraMetadata.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_BGGR to "BGGR",
            CameraMetadata.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGB to "RGB",
            CameraMetadata.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_MONO to "MONO",
            CameraMetadata.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_NIR to "NIR",
        )
        private val ILLUMINANT_NAMES = mapOf(
            CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_DAYLIGHT to "DAYLIGHT",
            CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_FLUORESCENT to "FLUORESCENT",
            CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_TUNGSTEN to "TUNGSTEN",
            CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_FLASH to "FLASH",
            CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_STANDARD_A to "STANDARD_A",
            CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_STANDARD_B to "STANDARD_B",
            CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_STANDARD_C to "STANDARD_C",
            CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_D50 to "D50",
            CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_D55 to "D55",
            CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_D65 to "D65",
            CameraMetadata.SENSOR_REFERENCE_ILLUMINANT1_D75 to "D75",
        )
    }
}

/** Face detection of the camera: SIMPLE (rectangles, cheap) preferred, otherwise FULL; 0 = none (docs/18 §3.1). */
internal fun faceDetectMode(ch: CameraCharacteristics): Int {
    val modes = ch.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES)?.toList().orEmpty()
    val max = ch.get(CameraCharacteristics.STATISTICS_INFO_MAX_FACE_COUNT) ?: 0
    return when {
        max <= 0 -> 0
        // FULL first: eyes for eye focus and stable identifiers (docs/18 §7)
        CameraMetadata.STATISTICS_FACE_DETECT_MODE_FULL in modes -> CameraMetadata.STATISTICS_FACE_DETECT_MODE_FULL
        CameraMetadata.STATISTICS_FACE_DETECT_MODE_SIMPLE in modes -> CameraMetadata.STATISTICS_FACE_DETECT_MODE_SIMPLE
        else -> 0
    }
}
