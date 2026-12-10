package app.nlg.core.engine

import android.hardware.HardwareBuffer
import android.view.Surface

/**
 * Viewfinder of the engine (docs/07, 12 §4): show camera frames as a HardwareBuffer without copying.
 * M1: pass-through; from M2 with the film chain. Thread-safe; [frame] runs on the camera thread.
 */
class Viewfinder private constructor(private var handle: Long) : AutoCloseable {

    data class Stats(
        val frames: Long,
        val dropped: Long,
        val lastMs: Double,
        val meanMs: Double,
        val fps: Double,
        val bufferWidth: Int,
        val bufferHeight: Int,
        val surfaceWidth: Int,
        val surfaceHeight: Int,
        val externalFormat: Long,
        val vkFormat: Int,
        val filmActive: Boolean,
        /** Frames with cross-fade on a film change (07 §6), counted since creation. */
        val crossfadeFrames: Long,
        /** Films used since creation (docs/17 §4.5). */
        val filmChanges: Long,
        /** Film changes with pre-baked or freshly baked tables (docs/17 §4.3). */
        val prebakeHits: Long,
        val prebakeMisses: Long,
        /** Frames over 30 ms since creation (docs/38). */
        val slowFrames: Long,
        /** Displayed images with a gap of more than 1.5 camera intervals since creation (docs/38 §13). */
        val lateFrames: Long = 0,
        /** Running and started photo developments since the start (docs/38 §13, quality control). */
        val developActive: Int = 0,
        val developStarted: Long = 0,
        val lastError: String,
        /** Median and 95th percentile of the frame time over the last 256 frames (docs/32 §3). */
        val p50Ms: Double = 0.0,
        val p95Ms: Double = 0.0,
        /** GPU time per pass (moving average): metering grid, prepasses, film pass; 0 without GPU timestamps. */
        val gpuMeterMs: Double = 0.0,
        val gpuPreMs: Double = 0.0,
        val gpuFilmMs: Double = 0.0,
    )

    /** Uniform values of the film preview (docs/08 §3): change without rebaking. */
    data class FilmSettings(
        val ev: Float = 0f,
        val push: Float = 0f,
        val contrast: Float = 1f,
        val grain: Float = 1f,
        val brightnessEv: Float = 0f,
        val filtrationCc: List<Float> = listOf(0f, 0f, 0f),
        val printerPoints: List<Float> = listOf(0f, 0f, 0f),
        val halation: Float = 1f,   // factor; 0 = off (quality level)
        val adjacency: Float = 1f,  // factor; 0 = off (quality level)
        /** Shadows (09 §4.4): black point of the output, −1 … +1; does not change the "Original" status. */
        val shadows: Float = 0f,
        /** Strength of the preset (docs/27): 0 neutral reference … 1 full preset. */
        val strength: Float = 1f,
        // Lens and color crossover (docs/33 N1), strengths 0 = off
        val lateralCa: Float = 0f,          // lateral chromatic aberration in ‰ magnification in the corner
        val vignetteEv: Float = 0f,         // vignette in EV in the corner
        val vignetteShape: Float = 0.5f,    // 0 soft … 1 hard
        val fringe: Float = 0f,             // color fringing 0 … 1
        val fringeWidthUm: Float = 20f,
        val fringeThresholdEv: Float = 2.5f,
        val fringeMode: Float = 0f,         // 0 highlights, 1 all edges
        val fringeHue: Float = 285f,
        val crossShadowHue: Float = 120f,   // color crossover
        val crossShadow: Float = 0f,
        val crossHighHue: Float = 300f,
        val crossHigh: Float = 0f,
        // Wave N2 (docs/33)
        val misregRxUm: Float = 0f, val misregRyUm: Float = 0f, val misregBxUm: Float = 0f, val misregByUm: Float = 0f,
        val fade: Float = 0f, val fadeLight: Float = 0f, val yellowing: Float = 0f,
        val paperTexture: Float = 0f, val textureUm: Float = 80f,
        val dust: Float = 0f, val dustUm: Float = 40f, val scratches: Float = 0f,
        /** Lateral CA also in the center: share of the edge offset as a fixed offset, 0 = real lens. */
        val lateralCaCenter: Float = 0f,
        /** Color strength of the lateral CA (0 … 1) inside and outside; in between it varies with the distance from the center. */
        val lateralCaColorInner: Float = 0.75f, val lateralCaColorOuter: Float = 0.66f,
        /** Lateral CA (docs/33 §3.1): lens type 0 singlet, 1 achromat, 2 apochromat. Old recipes: singlet. */
        val lateralCaType: Float = 0f,
        /** Profile of the lateral CA: 0 proportional to the image height … 1 to the image height³. Old recipes: 1. */
        val lateralCaProfile: Float = 1f,
        /** Bloom: scatter of the scene light, 1 = 100 % (0 … 2). Old recipes: off. */
        val bloom: Float = 0f,
        /** Highlights: shoulder of the output (−3 … +3, 0 = like the film). Old recipes: 0. */
        val highlights: Float = 0f,
        /** Bloom "highlights only": 0 all light … 1 only light above the threshold. Default and old recipes: 75 %. */
        val bloomHighlights: Float = 0.75f,
        // Split toning: hue (°) and strength 0 … 1 for shadows and highlights, balance −2.5 … +2.5 (0 = 50/50, + more highlights)
        val splitShadowHue: Float = 220f,
        val splitShadow: Float = 0f,
        val splitHighHue: Float = 45f,
        val splitHigh: Float = 0f,
        val splitBalance: Float = 0f,
        /** Matte: black lifted (0 = off, 1 = black at 0.04 linear), white stays. */
        val matte: Float = 0f,
        /** Bloom tint: strength 0 … 1 (0 = light sources in the color of the light). Old recipes: off. */
        val bloomTint: Float = 0f,
        /** Bloom tint: hue in degrees, default 30° (warm orange). */
        val bloomTintHue: Float = 30f,
        /** Neutral bloom: 0 light sources in the color of the light … 1 in the white of the scene. Old recipes: 0. */
        val bloomNeutral: Float = 0f,
        /**
         * Live controls without a property of their own (without legacy.name in module.yaml): qualified name → value. If a
         * name is missing, the default applies. Access uniformly via get/with (FilmSettingFields.kt); unknown names do
         * not go to the engine. Canonically this never holds a name that has a field in the table
         * ([FilmSettingFields.QUALIFIED]); its value belongs in the property. [RecipeSettings.fromNamed] keeps
         * to that. Anyone filling extra by hand only takes names for which [FilmSettingFields.indexOf] returns −1; otherwise
         * equal looks do not count as equal (equals).
         */
        val extra: Map<String, Float> = emptyMap(),
    ) {
        // Order, names and defaults of the values come from the modules (modules/*/module.yaml); lab/tools/
        // gen_modules.py writes the engine's field table (engine/src/film/film_settings_fields.h) and
        // FilmSettingFields.kt with packFields, unpackFields, get and with from them. A control with legacy.name needs a
        // property here with the same default (FilmSettingFieldsTest checks that).

        /** All values in the order of the engine (JNI read_settings), strength instead of "neutral". */
        fun toEngineArray(): FloatArray = packFields()

        companion object {
            /**
             * Counterpart to [toEngineArray]; [v] has exactly [FilmSettingFields.COUNT] values as from the engine. The
             * array carries no [extra]: anyone who needs it sets it afterwards (`copy(extra = …)`).
             */
            fun fromEngineArray(v: FloatArray): FilmSettings {
                require(v.size == FilmSettingFields.COUNT) { "${v.size} values instead of ${FilmSettingFields.COUNT}" }
                return unpackFields(v)
            }
        }
    }

    /** Switches the film preview off. Films come only from signed packs ([setFilmFromPack]). */
    fun clearFilm() = guarded { h -> nativeClearFilm(h) }

    /**
     * Bake the film preview from the preset pack on the device (docs/12 §5). Film and output as short names,
     * scene light as color temperature in K; [exposureIndex] 0 = nominal speed. [filters]: front filters in the
     * order before the lens, [aging]: aging (short names from the pack), [cross]: cross processing (then one
     * of the crossed outputs). [adjust]: adjustments as JSON (groups from other films, baked values; docs/12 M5).
     * Runs blocking (≈0.3 s).
     */
    fun setFilmFromPack(packDirectory: String, film: String, output: String, cctK: Double, exposureIndex: Double = 0.0,
                        filters: List<String> = emptyList(), aging: String? = null, cross: Boolean = false,
                        adjust: String? = null) = guarded { h ->
        val look = NativeLook(packDirectory, film, output, cctK, exposureIndex, filters, aging, cross, adjust)
        nativeSetFilmPack(h, look.text, look.values)?.let { throw IllegalStateException("film: $it") }
    }

    /**
     * Pre-baking for the preset carousel (docs/17 §4.3): same arguments as [setFilmFromPack], the tables end up
     * only in the engine's cache (at most 6). May run in parallel to [setFilmFromPack]. Throws on errors.
     */
    fun prebakeFromPack(packDirectory: String, film: String, output: String, cctK: Double, exposureIndex: Double = 0.0,
                        filters: List<String> = emptyList(), aging: String? = null, cross: Boolean = false,
                        adjust: String? = null) = guarded { h ->
        val look = NativeLook(packDirectory, film, output, cctK, exposureIndex, filters, aging, cross, adjust)
        nativePrebakeFilmPack(h, look.text, look.values)?.let { throw IllegalStateException("prebake: $it") }
    }

    /** Whether [setFilmFromPack] with these arguments would manage without baking (light in steps of 10 mired). */
    fun isPrebaked(packDirectory: String, film: String, output: String, cctK: Double, exposureIndex: Double = 0.0,
                   filters: List<String> = emptyList(), aging: String? = null, cross: Boolean = false,
                   adjust: String? = null): Boolean = runCatching {
        val look = NativeLook(packDirectory, film, output, cctK, exposureIndex, filters, aging, cross, adjust)
        guarded { h -> nativeFilmPackReady(h, look.text, look.values) }
    }.getOrDefault(false)

    /** Discard pre-baked tables (memory is short). */
    fun clearPrebaked() {
        ifOpen(Unit) { h -> nativeClearPrebaked(h) }
    }

    fun setFilmSettings(s: FilmSettings) {
        ifOpen(Unit) { h -> nativeSetFilmSettings(h, s.toEngineArray()) }
    }

    /**
     * HQ preview in the viewfinder (docs/09 §4.1); false: without lateral CA, color fringing, halation, adjacency effects, bloom and light sources.
     * Film tables and grain remain, the photo never changes. Takes effect from the next image, also across film changes.
     */
    fun setHqPreview(on: Boolean) {
        ifOpen(Unit) { h -> nativeSetHqPreview(h, on) }
    }

    /**
     * Format of the photo as long : short side (0 = whole camera image). The vignette refers in the viewfinder, as in the photo,
     * to the corner of the format, not of the camera image. Takes effect from the next image.
     */
    fun setFrameAspect(aspect: Double) {
        ifOpen(Unit) { h -> nativeSetFrameAspect(h, aspect) }
    }

    /**
     * Multiple exposure (docs/13 §4.1): keep the exposure of the next frame as a ghost image (accumulates); takes effect
     * if the bake contains the block. [clearExposures] discards all.
     */
    fun captureExposure() {
        ifOpen(Unit) { h -> nativeCaptureExposure(h) }
    }

    fun clearExposures() {
        ifOpen(Unit) { h -> nativeClearExposures(h) }
    }

    val exposureCount: Int get() = ifOpen(0) { h -> nativeExposureCount(h) }

    /**
     * Exposure meter of the viewfinder (docs/22 §4): center-weighted geometric mean of the most recently displayed
     * camera image (linear Y) without the HDR underexposure and without the controls; null = none yet. The development
     * brings the raw to this value.
     */
    val meter: Double? get() = ifOpen(0.0) { h -> nativeMeter(h) }.takeIf { it > 0.0 && it.isFinite() }

    /**
     * Demand for global lift of the viewfinder in EV, relative to the camera without exposure compensation (docs/22 §6);
     * positive = scene too dark. 0 without a meter value. The app uses it to brighten via the camera first.
     */
    val liftNeedEv: Double get() = ifOpen(0.0) { h -> nativeLiftNeed(h) }.takeIf { it.isFinite() } ?: 0.0

    /**
     * Exposure of the camera for the frame with this sensor timestamp (exposure time in s × ISO/100 × boost/100)
     * and the exposure compensation of the auto mode in this frame ([compEv] in EV, negative = tighter;
     * HDR underexposure). The viewfinder backs the compensation out (docs/22 §6). Call from every camera result.
     */
    fun setFrameExposure(timestampNs: Long, exposure: Double, compEv: Double = 0.0) {
        ifOpen(Unit) { h -> nativeSetFrameExposure(h, timestampNs, exposure, compEv) }
    }

    /**
     * Camera calibration (docs/22 §6.1): grid of the raw ([cameraRgb], camera RGB linear, 3 values per cell) for the frame with
     * [timestampNs]; the camera's color matrices and neutral point turn it into linear sRGB.
     */
    fun calibRaw(timestampNs: Long, cameraRgb: FloatArray, width: Int, height: Int, cm1: DoubleArray, cm2: DoubleArray?,
                 cc1: DoubleArray?, cc2: DoubleArray?, illuminant1: Int, illuminant2: Int, neutral: DoubleArray) {
        // under the read lock: close() waits until a still running calibration worker is finished (audit 2026-11-24)
        ifOpen(Unit) { h ->
            nativeCalibRaw(h, timestampNs, cameraRgb, width, height, cm1, cm2, cc1, cc2, illuminant1, illuminant2, neutral)
        }
    }

    /** Discards the camera calibration measurement (camera start). */
    fun calibReset() {
        ifOpen(Unit) { h -> nativeCalibReset(h) }
    }

    /**
     * Named input [input] of module [module] (module.yaml inputs, names in [ModuleInputs]); [values] has exactly
     * as many values as the input. E.g. double exposure (docs/26): weighting of the ghost image via
     * [ModuleInputs.MULTI_EXPOSURE_EV_LAST] and [ModuleInputs.MULTI_EXPOSURE_EV_OTHERS] (NaN = evEach of the block),
     * position via [ModuleInputs.MULTI_EXPOSURE_MATRIX] (row by row around the image center) and
     * [ModuleInputs.MULTI_EXPOSURE_SHIFT] (offset in fractions of the long side). Stays across film changes.
     * Unknown module, unknown input, wrong number of values or an input with `set_by: engine`:
     * [IllegalArgumentException].
     */
    fun setModuleInputs(module: String, input: String, values: FloatArray) {
        ifOpen(Unit) { h ->
            require(nativeSetModuleInputs(h, module, input, values)) { "module input $module.$input (${values.size})" }
        }
    }

    /**
     * Ghost image from an image instead of the next frame (docs/26 §4): RGBA 8 bit (direct buffer), in the orientation
     * of the camera image (like the sensor), e.g. the darkroom preview. Replaces an existing ghost image.
     */
    fun setGhost(rgba: java.nio.ByteBuffer, width: Int, height: Int): Boolean =
        ifOpen(false) { h -> nativeSetGhostRgba(h, rgba, width, height) }

    /** Depth estimation of the bokeh: > 0 turns the images for [takeDetectFrame] on, 0 = off. One is drawn per empty poll. */
    fun setDetectRate(hz: Double) {
        ifOpen(Unit) { h -> nativeSetDetectRate(h, hz) }
    }

    /**
     * Newest image for detection in [out] (direct buffer, RGB, 3 bytes per pixel, orientation of the camera buffer, long
     * side [DETECT_SIZE]): width and height, null = no new one.
     */
    fun takeDetectFrame(out: java.nio.ByteBuffer): Pair<Int, Int>? = ifOpen(null) { h ->
        val r = nativeTakeDetectFrame(h, out)
        if (r == 0) null else (r ushr 16) to (r and 0xFFFF)
    }

    /**
     * Bokeh in the viewfinder (docs/35 K6); [lens] null = off. [lens]: aperture, focal length (mm), distance of depth 1 (m),
     * blades, roundness, bright rim, soft share, spherical aberration, longitudinal chromatic aberration (µm),
     * then the lens values from docs/42, the screen orientation and the values from docs/43 (exactly [BOKEH_VALUES]
     * values, order
     * as nlg_viewfinder_set_bokeh; BokehLens.viewfinderValues in core/media builds them). [depth]: [w] × [h] values in the orientation of the
     * camera buffer, 1 = near (null = none yet, the image stays sharp); [focusU], [focusV] in the camera buffer.
     * Also from the depth estimation thread.
     */
    fun setBokeh(lens: FloatArray?, depth: FloatArray?, w: Int, h: Int, focusU: Float, focusV: Float) = ifOpen(Unit) { hd ->
        if (EngineFeatures.BOKEH) nativeSetBokeh(hd, lens != null, lens, depth, w, h, focusU, focusV)
    }

    /**
     * Depth of the scene for the modules that read it (module.yaml `reads: [scene.depth]`, e.g. haze): [w] × [h]
     * values in the orientation of the camera buffer over the whole buffer, 1 = near; null = none. Also from the depth
     * estimation thread.
     */
    fun setSceneDepth(depth: FloatArray?, w: Int, h: Int) = ifOpen(Unit) { hd -> nativeSetSceneDepth(hd, depth, w, h) }

    /** Current values; after [setFilmFromPack] the defaults of the preset. */
    fun filmSettings(): FilmSettings = guarded { h -> FilmSettings.fromEngineArray(nativeFilmSettings(h)) }

    /** Binds the display surface (SurfaceView). Throws on errors. */
    fun attach(surface: Surface) {
        guarded { h -> nativeAttach(h, surface) }?.let { throw IllegalStateException("viewfinder: $it") }
    }

    fun detach() {
        ifOpen(Unit) { h -> nativeDetach(h) }
    }

    /** rotationDegrees: clockwise rotation that makes the camera image upright; mirror for the front camera. */
    fun setOrientation(rotationDegrees: Int, mirror: Boolean) {
        ifOpen(Unit) { h -> nativeSetOrientation(h, rotationDegrees, mirror) }
    }

    /** Shows a frame; returns only when the GPU has read the buffer. Returns an error message or null. */
    fun frame(buffer: HardwareBuffer, timestampNs: Long): String? =
        ifOpen("closed") { h -> nativeFrame(h, buffer, timestampNs) }

    /**
     * Diagnostics (docs/38 §13): counters of the camera since its start, images discarded by the ImageReader ([dropped]) and
     * changes of the repeating request ([requests]). On a stutter the viewfinder says what changed since the last image.
     */
    fun noteCamera(dropped: Long, requests: Long) {
        ifOpen(Unit) { h -> nativeNoteCamera(h, dropped, requests) }
    }

    fun stats(): Stats {
        val error = arrayOfNulls<String>(1)
        val v = guarded { h -> nativeStats(h, error) }
        return Stats(
            frames = v[0].toLong(), dropped = v[1].toLong(), lastMs = v[2], meanMs = v[3], fps = v[4],
            bufferWidth = v[5].toInt(), bufferHeight = v[6].toInt(), surfaceWidth = v[7].toInt(),
            surfaceHeight = v[8].toInt(), externalFormat = v[9].toLong(), vkFormat = v[10].toInt(),
            filmActive = v[11] != 0.0, crossfadeFrames = v[12].toLong(), filmChanges = v[13].toLong(),
            prebakeHits = v[14].toLong(), prebakeMisses = v[15].toLong(), slowFrames = v.getOrElse(16) { 0.0 }.toLong(),
            lateFrames = v.getOrElse(17) { 0.0 }.toLong(), developActive = v.getOrElse(18) { 0.0 }.toInt(),
            developStarted = v.getOrElse(19) { 0.0 }.toLong(),
            lastError = error[0].orEmpty(),
            p50Ms = v.getOrElse(20) { 0.0 }, p95Ms = v.getOrElse(21) { 0.0 },
            gpuMeterMs = v.getOrElse(22) { 0.0 }, gpuPreMs = v.getOrElse(23) { 0.0 }, gpuFilmMs = v.getOrElse(24) { 0.0 },
        )
    }

    /**
     * Long calls (baking) run on threads other than [close]. They hold the read lock, [close] waits with the
     * write lock until they are done; otherwise [close] frees the engine in the middle of baking (crash when leaving
     * the viewfinder, found in the device test DoubleRollLongTest).
     */
    private val life = java.util.concurrent.locks.ReentrantReadWriteLock()

    /** Like [guarded], but after [close] quietly [default] instead of an exception (calls from background threads). */
    private inline fun <T> ifOpen(default: T, block: (Long) -> T): T {
        life.readLock().lock()
        try {
            val h = handle
            return if (h == 0L) default else block(h)
        } finally {
            life.readLock().unlock()
        }
    }

    private inline fun <T> guarded(block: (Long) -> T): T {
        life.readLock().lock()
        try {
            return block(checkOpen())
        } finally {
            life.readLock().unlock()
        }
    }

    @Synchronized
    override fun close() {
        life.writeLock().lock()
        try {
            if (handle != 0L) {
                nativeDestroy(handle)
                handle = 0L
            }
        } finally {
            life.writeLock().unlock()
        }
    }

    /**
     * Replaces the native viewfinder and its Vulkan device after [DEVICE_LOST] (docs/49 VF-02). Everything set on the
     * old one (surface, film, settings, bokeh, exposures) is gone; the caller sets it again. Throws if the new one fails.
     */
    @Synchronized
    fun recreate() {
        life.writeLock().lock()
        try {
            if (handle != 0L) nativeDestroy(handle)
            handle = 0L
            val error = arrayOfNulls<String>(1)
            handle = nativeCreate(error)
            if (handle == 0L) throw IllegalStateException("viewfinder: ${error[0]}")
        } finally {
            life.writeLock().unlock()
        }
    }

    private fun checkOpen(): Long = handle.takeIf { it != 0L } ?: throw IllegalStateException("viewfinder closed")

    companion object {
        /** Long side of the image for detection (FrameMeter::kDetectSize). */
        const val DETECT_SIZE = 518
        /** Number of values in [setBokeh] (NLG_VIEWFINDER_BOKEH_VALUES of the engine). */
        const val BOKEH_VALUES = 32
        /** Error of [frame] after a lost Vulkan device (viewfinder::kDeviceLost): only [recreate] helps. */
        const val DEVICE_LOST = "Vulkan device lost"

        init {
            NlgEngine.load()
        }

        /** Creates the viewfinder with its own Vulkan context. Throws if Vulkan or the display extensions are missing. */
        fun create(): Viewfinder {
            val error = arrayOfNulls<String>(1)
            val h = nativeCreate(error)
            if (h == 0L) throw IllegalStateException("viewfinder: ${error[0]}")
            return Viewfinder(h)
        }

        @JvmStatic private external fun nativeCreate(error: Array<String?>): Long
        @JvmStatic private external fun nativeDestroy(handle: Long)
        @JvmStatic private external fun nativeAttach(handle: Long, surface: Surface): String?
        @JvmStatic private external fun nativeDetach(handle: Long)
        @JvmStatic private external fun nativeSetOrientation(handle: Long, rotation: Int, mirror: Boolean)
        @JvmStatic private external fun nativeFrame(handle: Long, buffer: HardwareBuffer, timestampNs: Long): String?
        @JvmStatic private external fun nativeStats(handle: Long, error: Array<String?>): DoubleArray
        @JvmStatic private external fun nativeNoteCamera(handle: Long, dropped: Long, requests: Long)
        @JvmStatic private external fun nativeClearFilm(handle: Long)
        // Look in each case as NativeLook.text and NativeLook.values
        @JvmStatic private external fun nativeSetFilmPack(handle: Long, lookText: Array<String?>, lookValues: DoubleArray): String?
        @JvmStatic private external fun nativePrebakeFilmPack(handle: Long, lookText: Array<String?>, lookValues: DoubleArray): String?
        @JvmStatic private external fun nativeFilmPackReady(handle: Long, lookText: Array<String?>, lookValues: DoubleArray): Boolean
        @JvmStatic private external fun nativeClearPrebaked(handle: Long)
        @JvmStatic private external fun nativeSetFilmSettings(handle: Long, values: FloatArray)
        @JvmStatic private external fun nativeFilmSettings(handle: Long): FloatArray
        @JvmStatic private external fun nativeSetHqPreview(handle: Long, on: Boolean)
        @JvmStatic private external fun nativeSetFrameAspect(handle: Long, aspect: Double)
        @JvmStatic private external fun nativeCaptureExposure(handle: Long)
        @JvmStatic private external fun nativeClearExposures(handle: Long)
        @JvmStatic private external fun nativeExposureCount(handle: Long): Int
        @JvmStatic private external fun nativeMeter(handle: Long): Double
        @JvmStatic private external fun nativeLiftNeed(handle: Long): Double
        @JvmStatic private external fun nativeSetFrameExposure(handle: Long, timestampNs: Long, exposure: Double, compEv: Double)
        @JvmStatic private external fun nativeCalibRaw(handle: Long, ts: Long, rgb: FloatArray, w: Int, h: Int, cm1: DoubleArray,
                                                       cm2: DoubleArray?, cc1: DoubleArray?, cc2: DoubleArray?, ill1: Int,
                                                       ill2: Int, neutral: DoubleArray)
        @JvmStatic private external fun nativeCalibReset(handle: Long)
        @JvmStatic private external fun nativeSetBokeh(handle: Long, on: Boolean, lens: FloatArray?, depth: FloatArray?, w: Int,
                                                       h: Int, focusU: Float, focusV: Float)
        @JvmStatic private external fun nativeSetDetectRate(handle: Long, hz: Double)
        @JvmStatic private external fun nativeSetSceneDepth(handle: Long, depth: FloatArray?, w: Int, h: Int)
        @JvmStatic private external fun nativeTakeDetectFrame(handle: Long, out: java.nio.ByteBuffer): Int
        @JvmStatic private external fun nativeSetModuleInputs(handle: Long, module: String, input: String,
                                                              values: FloatArray): Boolean
        @JvmStatic private external fun nativeSetGhostRgba(handle: Long, rgba: java.nio.ByteBuffer, width: Int, height: Int): Boolean
    }
}
