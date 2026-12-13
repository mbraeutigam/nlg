package app.nlg.core.media

import app.nlg.core.presets.Adjustments
import app.nlg.core.presets.EffectLabel
import app.nlg.core.presets.LookFields
import app.nlg.core.presets.LookFile
import app.nlg.core.presets.LookSpec
import app.nlg.core.presets.putEffects
import app.nlg.core.settings.AppSettings
import app.nlg.core.settings.Aspect
import app.nlg.core.settings.Compression
import app.nlg.core.settings.FileFormat
import app.nlg.core.settings.OutputColorSpace
import app.nlg.core.settings.Resolution
import org.json.JSONArray
import org.json.JSONObject

/**
 * Recipe of a capture (docs/04 §5, 12 M3): everything the development needs to reproduce the image from the DNG
 * exactly the same way. Lies as JSON next to the DNG, format 3 ([LookFile]); older recipes migrate on reading
 * via RecipeV1.
 */
data class Recipe(
    /** Film, output, filters, aging, cross, scene light (null = measured from the capture) and adjustments. */
    override val look: LookSpec,
    /** Live controls as in the viewfinder by qualified name (core.ev, core.push …); empty = default values of the film. */
    val settings: Map<String, Float> = emptyMap(),
    /** Own preset the look comes from (origin of the values); the values themselves are in the recipe. */
    val userPreset: String? = null,
    /** File settings at capture (format, compression, size, color space; 09 §2); null = current settings. */
    val file: RecipeFile? = null,
    /** Capture location, only if "Standort speichern" (save location) was on (09 §3.5). */
    val location: Exif.Location? = null,
    val capturedAt: String = "",
    val camera: Map<String, Any?> = emptyMap(),
    /** Result of the last development (light, status, times, JPEG URI). */
    val developed: Map<String, Any?> = emptyMap(),
    /** Multiple exposure (docs/13 §4.1, docs/26): earlier partial exposures, files next to the DNG. */
    val exposures: List<RecipeExposure> = emptyList(),
    /** Double exposure (docs/26): EV of the last exposure (this DNG); null = evEach of the block. */
    val exposureEv: Double? = null,
    /** Zoom at capture (docs/14 §4.4); null = none. */
    val zoom: RecipeZoom? = null,
    /** Focus at capture, for information only (docs/14 §4.4); null = continuous autofocus. */
    val focus: RecipeFocus? = null,
    /** HDR capture (docs/16); null = single image. */
    val hdr: RecipeHdr? = null,
    /**
     * Face at capture as the development's metering region (docs/22): [x0, y0, x1, y1] in 0 … 1 of the viewfinder image
     * (that is, of the zoomed image field), rotated into the pose of the sensor. The development converts it with [zoom] to the
     * raw. null = center-weighted.
     */
    val face: List<Double>? = null,
    /**
     * Viewfinder measurement at the trigger (docs/22 §4): center-weighted geometric mean of the displayed
     * camera image. The development brings the raw to this value so that the photo becomes as bright as the viewfinder; [face]
     * then does not count. null = own measurement (older captures).
     */
    val viewMeter: Double? = null,
    /** Film roll (docs/23): identifier of the roll and frame number from 1; null = no roll. */
    val roll: String? = null,
    val frame: Int? = null,
    /** Long exposure (docs/25); null = none. */
    val long: RecipeLong? = null,
    /** Bokeh from the depth map (docs/35 K6); null = none. */
    val bokeh: RecipeBokeh? = null,
    /**
     * Format indication and unknown fields of a newer version; written back unchanged on saving
     * (docs/09 §2).
     */
    val format: String = FORMAT,
    val extra: Map<String, Any?> = emptyMap(),
    /** Names and modules of the look that this version does not know; written back unchanged on saving (spec §5.4). */
    val unknown: LookFile.Unknown = LookFile.Unknown(),
    /** Effect recipe that the look carries (docs/51 §2.2); null = none. */
    val effects: EffectLabel? = null,
) : LookFields by look {
    /** Recipe from individual fields as before [LookSpec] (same order and defaults). */
    constructor(
        film: String,
        output: String,
        filters: List<String> = emptyList(),
        aging: String? = null,
        cross: Boolean = false,
        cctK: Double? = null,
        settings: Map<String, Float> = emptyMap(),
        adjustments: Adjustments = Adjustments(),
        userPreset: String? = null,
        file: RecipeFile? = null,
        location: Exif.Location? = null,
        capturedAt: String = "",
        camera: Map<String, Any?> = emptyMap(),
        developed: Map<String, Any?> = emptyMap(),
        exposures: List<RecipeExposure> = emptyList(),
        exposureEv: Double? = null,
        zoom: RecipeZoom? = null,
        focus: RecipeFocus? = null,
        hdr: RecipeHdr? = null,
        face: List<Double>? = null,
        viewMeter: Double? = null,
        roll: String? = null,
        frame: Int? = null,
        long: RecipeLong? = null,
        bokeh: RecipeBokeh? = null,
        format: String = FORMAT,
        extra: Map<String, Any?> = emptyMap(),
        unknown: LookFile.Unknown = LookFile.Unknown(),
    ) : this(LookSpec(film, output, filters, aging, cross, cctK, adjustments), settings, userPreset, file, location, capturedAt, camera, developed, exposures, exposureEv, zoom, focus, hdr, face, viewMeter, roll, frame, long, bokeh, format, extra, unknown)

    /** Recipe of a higher major version; is developed with the known values. */
    val isNewerFormat: Boolean get() = formatMajor(format) > FORMAT_MAJOR

    fun toJson(): JSONObject = JSONObject().apply {
        put("format", if (isNewerFormat) format else FORMAT)
        look.write(this, settings, unknown)
        put("userPreset", userPreset ?: JSONObject.NULL)
        file?.let { put("file", it.toJson()) }
        location?.let {
            put("location", JSONObject().put("lat", it.latitude).put("lon", it.longitude)
                .put("alt", it.altitude ?: JSONObject.NULL).put("timeMs", it.timeMs))
        }
        put("capturedAt", capturedAt)
        put("camera", JSONObject(camera.mapValues { it.value ?: JSONObject.NULL }))
        put("developed", JSONObject(developed.mapValues { it.value ?: JSONObject.NULL }))
        if (exposures.isNotEmpty()) put("exposures", JSONArray(exposures.map { it.toJson() }))
        exposureEv?.let { put("exposureEv", it) }
        zoom?.let { put("zoom", JSONObject().put("ratio", it.ratio).put("crop", it.crop)) }
        focus?.let { put("focus", JSONObject().put("x", it.x).put("y", it.y).put("locked", it.locked).put("source", it.source)) }
        hdr?.let { put("hdr", it.toJson()) }
        face?.let { put("face", JSONArray(it)) }
        viewMeter?.let { put("viewMeter", it) }
        roll?.let { put("roll", it) }
        frame?.let { put("frame", it) }
        long?.let { put("long", it.toJson()) }
        bokeh?.let { put("bokeh", it.toJson()) }
        putEffects(effects)
        extra.forEach { (k, v) -> if (!has(k)) put(k, v ?: JSONObject.NULL) }
    }

    companion object {
        const val FORMAT = "nlg.recipe/3"
        /** Format indication of a recipe read without format (oldest recipes, format 1). */
        const val OLD_FORMAT = "nlg.recipe/1"
        /** Major version of this app; higher ones are read anyway (docs/09 §2). */
        const val FORMAT_MAJOR = 3

        /** Major version from "nlg.recipe/N" (also "N.M"); if missing, 1 applies. */
        fun formatMajor(format: String?): Int = LookFile.major(format)

        /**
         * Reads every recipe format: before 3 (also without indication) via RecipeV1, 3 and higher with the known values.
         * Invalid content of the look throws [IllegalArgumentException].
         */
        fun fromJson(json: JSONObject): Recipe {
            val o = LookSpec.v3(json)
            val v = LookFile.read(o)
            val effects = EffectLabel.of(o)
            // A label that this version cannot read is kept like an unknown field
            val known = if (effects != null) KNOWN + EffectLabel.KEY else KNOWN
            return Recipe(
                look = LookSpec.of(o, v),
                settings = v.live,
                userPreset = if (o.isNull("userPreset")) null else o.optString("userPreset").takeIf { it.isNotEmpty() },
                file = o.optJSONObject("file")?.let(RecipeFile::fromJson),
                location = o.optJSONObject("location")?.let {
                    Exif.Location(it.getDouble("lat"), it.getDouble("lon"),
                        if (it.isNull("alt")) null else it.optDouble("alt"), it.optLong("timeMs"))
                },
                capturedAt = o.optString("capturedAt", ""),
                camera = o.optJSONObject("camera")?.toMap().orEmpty(),
                developed = o.optJSONObject("developed")?.toMap().orEmpty(),
                exposures = o.optJSONArray("exposures")?.let { a -> (0 until a.length()).map { RecipeExposure.fromJson(a.get(it)) } }.orEmpty(),
                exposureEv = o.optDouble("exposureEv", Double.NaN).takeIf { it.isFinite() },
                zoom = o.optJSONObject("zoom")?.let { RecipeZoom(it.optDouble("ratio", 1.0), it.optDouble("crop", 1.0)) },
                focus = o.optJSONObject("focus")?.let {
                    RecipeFocus(it.optDouble("x"), it.optDouble("y"), it.optBoolean("locked"), it.optString("source", RecipeFocus.TAP))
                },
                hdr = o.optJSONObject("hdr")?.let(RecipeHdr::fromJson),
                face = o.optJSONArray("face")?.takeIf { it.length() == 4 }?.let { a -> (0 until 4).map { a.getDouble(it) } },
                viewMeter = o.optDouble("viewMeter", Double.NaN).takeIf { it.isFinite() && it > 0.0 },
                roll = o.optString("roll").takeIf { it.isNotEmpty() && !o.isNull("roll") },
                frame = o.optInt("frame", 0).takeIf { it > 0 },
                long = o.optJSONObject("long")?.let(RecipeLong::fromJson),
                bokeh = if (app.nlg.core.engine.EngineFeatures.BOKEH) o.optJSONObject("bokeh")?.let(RecipeBokeh::fromJson) else null,
                // Without indication it is a recipe from the time before the format indications, so format 1
                format = o.optString("format").ifEmpty { OLD_FORMAT },
                extra = o.keys().asSequence().filter { it !in known }.associateWith { k -> if (o.isNull(k)) null else o.get(k) },
                unknown = v.unknown,
                effects = effects,
            )
        }

        /** Known fields; all others end up in [Recipe.extra]. */
        private val KNOWN = setOf("format", "film", "output", "cctK", "settings", "modules", "variants", "groups",
            "userPreset", "file", "location", "capturedAt", "camera", "developed", "exposures", "exposureEv", "zoom",
            "focus", "hdr", "face", "viewMeter", "roll", "frame", "long", "bokeh")

        private fun JSONObject.toMap(): Map<String, Any?> =
            keys().asSequence().associateWith { k -> if (isNull(k)) null else get(k) }
    }
}

/**
 * Zoom of a capture (docs/14 §4.1): [ratio] as at the viewfinder (1 = main camera), [crop] the crop that the
 * development applies to the raw (ratio divided by the level of the module that delivered the raw; ≥ 1).
 */
data class RecipeZoom(val ratio: Double, val crop: Double)

/**
 * HDR capture of a capture (docs/16): method (SERIES, SERIES_HIGHLIGHTS, BRACKET), number of frames, exposures
 * of the frames after the trigger relative to the reference exposure (EV), underexposure of the series, noise reduction,
 * smallest ghost factor and BaselineExposure of the merged DNG.
 */
data class RecipeHdr(val method: String, val frames: Int, val evs: List<Double> = emptyList(), val underEv: Double = 0.0,
                     val nEff: Double = 1.0, val minGhost: Double = 1.0, val baselineEv: Double = 0.0) {
    fun toJson(): JSONObject = JSONObject().put("method", method).put("frames", frames).put("evs", JSONArray(evs))
        .put("underEv", underEv).put("nEff", nEff).put("minGhost", minGhost).put("baselineEv", baselineEv)

    companion object {
        fun fromJson(o: JSONObject) = RecipeHdr(o.optString("method"), o.optInt("frames", 1),
            o.optJSONArray("evs")?.let { a -> (0 until a.length()).map { a.getDouble(it) } }.orEmpty(),
            o.optDouble("underEv", 0.0), o.optDouble("nEff", 1.0), o.optDouble("minGhost", 1.0), o.optDouble("baselineEv", 0.0))
    }
}

/** Tapped focus point in the viewfinder image (0 … 1, upright) and whether focus and exposure were locked. */
data class RecipeFocus(val x: Double, val y: Double, val locked: Boolean, val source: String = TAP) {
    companion object {
        /** Origin of the focus point (docs/18 §2.3, §7): tapped, face, eye, image center. Older recipes without the field: tapped. */
        const val TAP = "tap"
        const val FACE = "face"
        const val EYE = "eye"
        const val CENTER = "center"
    }
}

/**
 * File settings of a photo (names as in [app.nlg.core.settings.AppSettings]). [fileFormat] empty = recipe from
 * before the format choice: JPEG.
 */
data class RecipeFile(val aspect: String, val compression: String, val resolution: String, val colorSpace: String,
                      val fileFormat: String = "") {
    fun toJson(): JSONObject = JSONObject().put("aspect", aspect).put("compression", compression)
        .put("resolution", resolution).put("colorSpace", colorSpace).put("fileFormat", fileFormat)

    /** As settings; unknown names take the default. */
    fun settings(base: AppSettings): AppSettings = base.copy(
        aspect = Aspect.entries.firstOrNull { it.name == aspect } ?: base.aspect,
        compression = Compression.entries.firstOrNull { it.name == compression } ?: base.compression,
        resolution = Resolution.entries.firstOrNull { it.name == resolution } ?: base.resolution,
        colorSpace = OutputColorSpace.entries.firstOrNull { it.name == colorSpace } ?: base.colorSpace,
        fileFormat = FileFormat.entries.firstOrNull { it.name == fileFormat } ?: FileFormat.JPEG,
    )

    companion object {
        fun of(s: AppSettings) = RecipeFile(s.aspect.name, s.compression.name, s.resolution.name, s.colorSpace.name,
            s.fileFormat.name)

        fun fromJson(o: JSONObject) = RecipeFile(o.optString("aspect"), o.optString("compression"),
            o.optString("resolution"), o.optString("colorSpace"), o.optString("fileFormat"))
    }
}

/**
 * Long exposure (docs/25): total duration in s, number of frames and kind (SMOOTH = mean, TRAILS = with
 * light trails). The film's reciprocity calculates with [durationS].
 */
data class RecipeLong(val durationS: Double, val frames: Int, val mode: String) {
    fun toJson(): JSONObject = JSONObject().put("duration", durationS).put("frames", frames).put("mode", mode)

    companion object {
        fun fromJson(o: JSONObject) = RecipeLong(o.optDouble("duration", 0.0), o.optInt("frames", 0), o.optString("mode", "SMOOTH"))
    }
}

/**
 * Earlier partial exposure (docs/26 §5): file next to the DNG, EV (null = evEach of the block), pose relative to the last
 * image (offset in fractions of the long side, rotation, mirroring), time for the reciprocity, origin.
 */
data class RecipeExposure(
    val file: String,
    val ev: Double? = null,
    val dx: Double = 0.0,
    val dy: Double = 0.0,
    val rotDeg: Double = 0.0,
    val mirror: Boolean = false,
    val shutterS: Double? = null,
    val source: String = CAMERA,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("file", file)
        ev?.let { put("ev", it) }
        if (dx != 0.0) put("dx", dx)
        if (dy != 0.0) put("dy", dy)
        if (rotDeg != 0.0) put("rotDeg", rotDeg)
        if (mirror) put("mirror", true)
        shutterS?.let { put("shutterS", it) }
        put("source", source)
    }

    companion object {
        const val CAMERA = "camera"
        const val GALLERY = "gallery"

        /** Object or (older recipes) only the file name. */
        fun fromJson(v: Any): RecipeExposure = when (v) {
            is JSONObject -> RecipeExposure(v.getString("file"), v.optDouble("ev", Double.NaN).takeIf { it.isFinite() },
                v.optDouble("dx", 0.0), v.optDouble("dy", 0.0), v.optDouble("rotDeg", 0.0), v.optBoolean("mirror", false),
                v.optDouble("shutterS", Double.NaN).takeIf { it.isFinite() && it > 0 }, v.optString("source", CAMERA))
            else -> RecipeExposure(v.toString())
        }
    }
}

