package app.nlg.core.settings

import org.json.JSONObject

/**
 * Settings of the app, phase 1 (docs/09 §8). Every setting has a sensible default; settings are not
 * film values and never change the "Original" status (09 §1). Stored as JSON with a schema version ([toJson]); unknown
 * or missing values fall back to the default so that older and newer versions stay readable.
 */
data class AppSettings(
    /** Simple mode or pro mode (docs/34). Without a settings file (new installation) simple, see [fromJson]. */
    val uiMode: UiMode = UiMode.SIMPLE,
    // A. Saving
    val fileFormat: FileFormat = FileFormat.JPEG,
    val compression: Compression = Compression.GRAIN,
    val resolution: Resolution = Resolution.STANDARD,
    val aspect: Aspect = Aspect.R3_2,
    val location: LocationMode = LocationMode.OFF,
    /** HDR capture (docs/16 §4). */
    val hdr: HdrMode = HdrMode.AUTO,
    /**
     * HDR in simple mode (docs/34 §3.1): true = off, false = automatic. Kept apart from [hdr] so that the Simple toggle
     * does not overwrite a Pro choice (series, bracket).
     */
    val hdrSimpleOff: Boolean = false,
    /** Depth map per capture saved (docs/35 §5.2); needs the downloaded depth model. */
    val saveDepth: Boolean = true,
    // B. Image & color
    val colorSpace: OutputColorSpace = OutputColorSpace.SRGB,
    // C. Camera view
    val preview: PreviewMode = PreviewMode.BALANCED,
    /** The viewfinder shows the camera image without film (the capture is still developed with the film). */
    val rawViewfinder: Boolean = false,
    /**
     * HQ preview in the viewfinder (docs/09 §4.1): off = viewfinder without lateral CA, halation, adjacency effects, bloom and light sources.
     * Default off. Applies in addition to [preview]; off takes precedence. The photo never changes.
     */
    val hqPreview: Boolean = false,
    val grid: Grid = Grid.OFF,
    val gridDiagonals: Boolean = false,
    val horizon: Horizon = Horizon.ON,
    /** Automatic focus point (docs/18 §2.4): faces only with the front camera, always, or center only. */
    val autoFocus: AutoFocusMode = AutoFocusMode.FRONT_FACES,
    // G. Privacy
    val stripLocationOnShare: Boolean = true,
    val crashReports: Boolean = false,
    /** Color space already chosen after the display (first start, 09 §5.1). */
    val colorSpaceChosen: Boolean = false,
    // Gallery view
    val gallerySort: GallerySort = GallerySort.CAPTURED,
    val galleryAscending: Boolean = false,
    val galleryGroup: GalleryGroup = GalleryGroup.NONE,
    /** The three hints in the viewfinder were shown or skipped; after that they never come again. */
    val tipsSeen: Boolean = false,
) {
    /** Mode in which the app actually runs: with a hidden switch always SIMPLE, otherwise the stored choice [uiMode]. */
    val activeUiMode: UiMode get() = UiMode.testOverride.value ?: if (UiMode.SWITCH_VISIBLE) uiMode else UiMode.SIMPLE

    fun toJson(): JSONObject = JSONObject().apply {
        put("version", VERSION)
        put("uiMode", uiMode.name)
        put("fileFormat", fileFormat.name)
        put("compression", compression.name)
        put("resolution", resolution.name)
        put("aspect", aspect.name)
        put("location", location.name)
        put("hdr", hdr.name)
        put("hdrSimpleOff", hdrSimpleOff)
        put("saveDepth", saveDepth)
        put("colorSpace", colorSpace.name)
        put("preview", preview.name)
        put("rawViewfinder", rawViewfinder)
        put("hqPreview", hqPreview)
        put("grid", grid.name)
        put("gridDiagonals", gridDiagonals)
        put("horizon", horizon.name)
        put("autoFocus", autoFocus.name)
        put("stripLocationOnShare", stripLocationOnShare)
        put("crashReports", crashReports)
        put("colorSpaceChosen", colorSpaceChosen)
        put("gallerySort", gallerySort.name)
        put("galleryAscending", galleryAscending)
        put("galleryGroup", galleryGroup.name)
        put("tipsSeen", tipsSeen)
    }

    companion object {
        const val VERSION = 1

        fun fromJson(o: JSONObject): AppSettings {
            val d = AppSettings()
            // Migrations: rewrite here for new schema versions (o.optInt("version"))
            return AppSettings(
                // Existing file without a key = update of an older version: pro, nothing changes for them (docs/34 §2.2)
                uiMode = enum(o, "uiMode", UiMode.PRO),
                fileFormat = enum(o, "fileFormat", d.fileFormat),
                compression = enum(o, "compression", d.compression),
                resolution = enum(o, "resolution", d.resolution),
                aspect = enum(o, "aspect", d.aspect),
                location = enum(o, "location", d.location),
                hdr = enum(o, "hdr", d.hdr),
                // Older files without a key: Simple was off when the shared HDR was off
                hdrSimpleOff = if (o.has("hdrSimpleOff")) o.optBoolean("hdrSimpleOff")
                    else enum(o, "hdr", d.hdr) == HdrMode.OFF,
                saveDepth = o.optBoolean("saveDepth", d.saveDepth),
                colorSpace = enum(o, "colorSpace", d.colorSpace),
                preview = enum(o, "preview", d.preview),
                rawViewfinder = o.optBoolean("rawViewfinder", d.rawViewfinder),
                hqPreview = o.optBoolean("hqPreview", d.hqPreview),  // older files without a key: off like the default
                grid = enum(o, "grid", d.grid),
                gridDiagonals = o.optBoolean("gridDiagonals", d.gridDiagonals),
                horizon = enum(o, "horizon", d.horizon),
                autoFocus = enum(o, "autoFocus", d.autoFocus),
                stripLocationOnShare = o.optBoolean("stripLocationOnShare", d.stripLocationOnShare),
                crashReports = o.optBoolean("crashReports", d.crashReports),
                colorSpaceChosen = o.optBoolean("colorSpaceChosen", d.colorSpaceChosen),
                gallerySort = enum(o, "gallerySort", d.gallerySort),
                galleryAscending = o.optBoolean("galleryAscending", d.galleryAscending),
                galleryGroup = enum(o, "galleryGroup", d.galleryGroup),
                tipsSeen = o.optBoolean("tipsSeen", d.tipsSeen),
            )
        }

        private inline fun <reified E : Enum<E>> enum(o: JSONObject, key: String, default: E): E =
            o.optString(key).let { v -> enumValues<E>().firstOrNull { it.name == v } } ?: default
    }
}

/** Sort order of the gallery: capture date or file name. */
enum class GallerySort { CAPTURED, NAME }

/** Grouping of the gallery by capture date; NONE = no groups. */
enum class GalleryGroup { NONE, DAY, WEEK, MONTH }

/** Mode of the UI: simple shows fewer controls, pro the whole app. Never changes data. */
enum class UiMode {
    SIMPLE, PRO;

    companion object {
        /** The simple/pro switch is hidden for now (as of 2026-11-20); while it is false the whole app runs in simple mode, the stored choice and all pro UI are kept. */
        const val SWITCH_VISIBLE = false

        /** Device tests only: mode that applies regardless of [SWITCH_VISIBLE] and the stored choice; null = as set. */
        val testOverride = kotlinx.coroutines.flow.MutableStateFlow<UiMode?>(null)
    }
}

/** File format of the developed photos (09 §3.1). */
enum class FileFormat(val extension: String, val mime: String) {
    JPEG("jpg", "image/jpeg"),
    JXL("jxl", "image/jxl"),
    WEBP("webp", "image/webp"),
}

/** Compression levels (09 §3.2): JPEG quality and chroma subsampling. */
enum class Compression(val quality: Int, val subsampling420: Boolean) {
    GRAIN(95, false),     // grain-faithful (default): 4:4:4
    BALANCED(90, false),  // balanced
    SMALL(82, true),      // small: 4:2:0
}

/** Output size (09 §3.3); 0 = full size of the capture. Downscaling happens in linear light. */
/**
 * Fixed photo size: the same for every zoom and every lens (smaller crops are scaled up). Reference frame
 * 4:3 like phone cameras; the format is cut from it (4:3 → 4080 × 3072, 1:1 → 3072 × 3072, docs/21).
 */
enum class Resolution(val frameLong: Int, val frameShort: Int) {
    STANDARD(4080, 3072), MP8(3264, 2448), MP4(2304, 1728), MP2(1632, 1224);

    val megapixels: Double get() = frameLong.toDouble() * frameShort / 1e6
}

/**
 * Aspect ratio = virtual film format (09 §3.4, 04 §4): long : short side and the long side of the format in mm
 * (determines the grain scale: at 6×6 the grain is finer relative to the image than at 35 mm).
 */
enum class Aspect(val long: Int, val short: Int, val formatLongMm: Double) {
    R3_2(3, 2, 36.0),      // 35 mm 24×36
    R4_3(4, 3, 36.0),      // full sensor area
    R1_1(1, 1, 56.0),      // 6×6
    R5_4(5, 4, 120.0),     // 4×5 inch
    R7_6(7, 6, 70.0),      // 6×7
    R16_9(16, 9, 36.0),
    R65_24(65, 24, 65.0),  // panorama on 35 mm
    ;

    val ratio: Double get() = long.toDouble() / short

    companion object {
        /** Formats of the simple mode (docs/34 §3.1); the others are in pro. */
        val SIMPLE = listOf(R3_2, R4_3, R1_1, R16_9)
    }
}

enum class LocationMode { OFF, COARSE, FINE }

/** Color space of the files (09 §5.1). */
enum class OutputColorSpace { SRGB, DISPLAY_P3 }

/** Live preview (09 §4.1): quality levels as in 07 §9; OFF = neutral viewfinder image without film. */
enum class PreviewMode { SAVER, BALANCED, MAX, OFF }

enum class Grid { OFF, THIRDS, QUARTERS, GOLDEN, FIBONACCI }

enum class Horizon { OFF, ON, TILTED_ONLY }

/**
 * Automatic focus point (docs/18 §2.4): on detected faces, otherwise image center; or always image center.
 * FRONT_FACES (default): face detection only with the front camera, only center on the back. The earlier value "FACES"
 * (faces on both cameras) is now called ALWAYS_FACES; a stored "FACES" falls back to the new default this way.
 */
enum class AutoFocusMode {
    FRONT_FACES, ALWAYS_FACES, CENTER;

    /** Faces determine the focus on this camera (facing as in CameraCapabilities: "front", "back" …). */
    fun facesOn(facing: String?): Boolean = this == ALWAYS_FACES || (this == FRONT_FACES && facing == "front")
}

/** HDR capture (docs/16 §4): automatic, series (M1), series + highlights (M3), exposure bracket (M2), off. */
enum class HdrMode { AUTO, SERIES, SERIES_HIGHLIGHTS, BRACKET, OFF }

