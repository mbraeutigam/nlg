package app.nlg.core.engine

import android.graphics.Bitmap
import android.graphics.ColorSpace
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Development in full quality (docs/12 M3): DNG → raw stage → tables at the measured light → film at full
 * resolution → sRGB 8 bit. Own Vulkan context; calls block and run one after another (background thread).
 */
class Developer private constructor(private var handle: Long) : AutoCloseable {

    /** What is developed. Short names as in the viewfinder ([Viewfinder.setFilmFromPack]). */
    data class Request(
        val dngPath: String,
        val packDirectory: String,
        val film: String,
        val output: String,
        val filters: List<String> = emptyList(),
        val aging: String? = null,
        val cross: Boolean = false,
        /** Scene light in K; 0 = from the capture. */
        val cctK: Double = 0.0,
        val exposureIndex: Double = 0.0,
        val meter: Meter = Meter.CENTER,
        /** Face as a metering region [x0, y0, x1, y1] in 0 … 1 of the raw (docs/22); only with [file]; null = none. */
        val meterRegion: List<Double>? = null,
        /**
         * Viewfinder meter value at release (docs/22 §4, [Viewfinder.meter]); only with [file]. The raw is brought to it
         * (crop = [Output.zoom]), [meter] and [meterRegion] then do not count. null = own metering.
         */
        val viewMeter: Double? = null,
        /**
         * Limit of the viewfinder meter value (docs/22 §4.1): the photo becomes at most 1 stop brighter than after its own
         * metering. Only for captures without a tapped point and without a face, otherwise the viewfinder applies.
         */
        val viewMeterLimit: Boolean = false,
        /** null = defaults of the film. */
        val settings: Viewfinder.FilmSettings? = null,
        /** Adjustments as JSON (groups from other films, baked values; docs/12 M5), null = none. */
        val adjust: String? = null,
        /** Output as a file (docs/09 §3); null = RGBA 8 bit as before (tests, development space). */
        val file: Output? = null,
    )

    /** File output: JPEG/JPEG XL 8 bit or TIFF 16 bit, upright, cropped to the film format, with color space. */
    data class Output(
        val format: Format = Format.JPEG,
        val displayP3: Boolean = false,
        /** long : short side, 0 = whole image */
        val aspect: Double = 0.0,
        /** long side of the film format in mm (grain scale) */
        val formatLongMm: Double = 36.0,
        /** 0 = full size */
        val megapixels: Double = 0.0,
        val quality: Int = 95,
        val subsampling420: Boolean = false,
        /** APP1 content (EXIF) for JPEG */
        val exif: ByteArray? = null,
        /** Crop to the format, centered (zoom over the raw, docs/14 §4.4); 1 = none. */
        val zoom: Double = 1.0,
        /** Reference frame of the photo size (e.g. 4080 × 3072), takes precedence over [megapixels]; 0 = none (docs/21). */
        val frameLong: Int = 0,
        val frameShort: Int = 0,
    ) {
        /** RGBA8: upright and cropped, 4 bytes per pixel in [Result.encoded] (the app encodes WebP). */
        enum class Format(val code: Int) { JPEG(1), TIFF16(2), JXL(3), RGBA8(4) }
    }

    enum class Meter { CENTER, SPOT, AVERAGE }

    /** Result: RGBA pixels (sRGB, rows from the top), size before rotation, EXIF orientation. */
    class Result(
        val width: Int,
        val height: Int,
        val orientation: Int,
        val cctK: Double,
        val clippedShare: Double,
        val rawMs: Double,
        val bakeMs: Double,
        val renderMs: Double,
        val status: String,
        /** RGBA pixels (without [Request.file]); empty for file output. */
        val rgba: ByteBuffer,
        /** Encoded file (with [Request.file]), upright. */
        val encoded: ByteArray? = null,
    )

    /**
     * Have shaders translated in advance: a small gray field through the film pass. After that the first photo after
     * app start no longer waits ≈ 0.8 s for the driver (docs/41 §7). Throws on errors.
     */
    @Synchronized
    fun warmUp(packDirectory: String, film: String, output: String) {
        nativeWarmUp(checkOpen(), packDirectory, film, output)?.let { fail("warm up", it) }
    }

    /** Result of [developEncoded]: the encoded file in a direct buffer, [Result.encoded] stays null. */
    class EncodedResult(val result: Result, val encoded: ByteBuffer)

    @Synchronized
    fun develop(r: Request): Result {
        val h = checkOpen()
        val text = arrayOfNulls<String>(1)
        val v = runDevelop(h, r, text)
        val w = v[0].toInt()
        val hgt = v[1].toInt()
        if (r.file != null) {
            val bytes = ByteArray(v[8].toInt())
            check(nativeCopyEncoded(h, bytes)) { "develop: encoded result missing" }
            return Result(w, hgt, v[2].toInt(), v[3], v[4], v[5], v[6], v[7], text[0].orEmpty(), ByteBuffer.allocate(0), bytes)
        }
        val pixels = ByteBuffer.allocateDirect(w * hgt * 4).order(ByteOrder.nativeOrder())
        check(nativeCopyRgba(h, pixels)) { "develop: result missing" }
        pixels.rewind()
        return Result(w, hgt, v[2].toInt(), v[3], v[4], v[5], v[6], v[7], text[0].orEmpty(), pixels)
    }

    /**
     * As [develop] with [Request.file], but the encoded file is copied into a direct [ByteBuffer] outside the Java heap
     * (TIFF 16 bit up to ≈ 75 MB) instead of a [ByteArray].
     */
    @Synchronized
    fun developEncoded(r: Request): EncodedResult {
        require(r.file != null) { "developEncoded needs Request.file" }
        val h = checkOpen()
        val text = arrayOfNulls<String>(1)
        val v = runDevelop(h, r, text)
        val encoded = ByteBuffer.allocateDirect(v[8].toInt())
        check(nativeCopyEncodedDirect(h, encoded)) { "develop: encoded result missing" }
        encoded.rewind()
        val result = Result(v[0].toInt(), v[1].toInt(), v[2].toInt(), v[3], v[4], v[5], v[6], v[7], text[0].orEmpty(),
            ByteBuffer.allocate(0))
        return EncodedResult(result, encoded)
    }

    /** Result of [developBitmap]: the RGBA8 output in an ARGB_8888 bitmap, [Result.encoded] stays null. */
    class BitmapResult(val result: Result, val bitmap: Bitmap)

    /**
     * As [develop] with [Request.file] in [Output.Format.RGBA8], but the engine writes the pixels straight into a
     * bitmap in [colorSpace] (pixel memory outside the Java heap). No direct buffer of up to 50 MB in between (KT-08).
     */
    @Synchronized
    fun developBitmap(r: Request, colorSpace: ColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)): BitmapResult {
        require(r.file?.format == Output.Format.RGBA8) { "developBitmap needs Request.file in RGBA8" }
        val h = checkOpen()
        val text = arrayOfNulls<String>(1)
        val v = runDevelop(h, r, text)
        val w = v[0].toInt()
        val hgt = v[1].toInt()
        val bitmap = Bitmap.createBitmap(w, hgt, Bitmap.Config.ARGB_8888, false, colorSpace)
        if (!nativeCopyEncodedBitmap(h, bitmap)) {
            bitmap.recycle()
            throw IllegalStateException("develop: encoded result missing")
        }
        val result = Result(w, hgt, v[2].toInt(), v[3], v[4], v[5], v[6], v[7], text[0].orEmpty(), ByteBuffer.allocate(0))
        return BitmapResult(result, bitmap)
    }

    private fun runDevelop(h: Long, r: Request, text: Array<String?>): DoubleArray {
        val s = r.settings?.toEngineArray()
        val o = r.file?.let {
            doubleArrayOf(it.format.code.toDouble(), if (it.displayP3) 1.0 else 0.0, it.aspect, it.formatLongMm, it.megapixels,
                it.quality.toDouble(), if (it.subsampling420) 1.0 else 0.0, it.zoom, it.frameLong.toDouble(),
                it.frameShort.toDouble(), *(r.meterRegion?.takeIf { m -> m.size == 4 } ?: List(4) { 0.0 }).toDoubleArray(),
                r.viewMeter ?: 0.0, if (r.viewMeterLimit) 1.0 else 0.0)
        }
        val look = NativeLook(r.packDirectory, r.film, r.output, r.cctK, r.exposureIndex, r.filters, r.aging, r.cross, r.adjust)
        return nativeDevelop(h, r.dngPath, look.text, look.values, r.meter.ordinal, s, o, r.file?.exif, text)
            ?: fail("develop", text[0])
    }

    /**
     * True after a [DeviceLostException] from this developer or one of its sessions: every later call fails, a new
     * developer is needed.
     */
    @Volatile
    var isLost = false
        private set

    /** Throws the error of a native call: [DeviceLostException] for a lost device, otherwise [IllegalStateException]. */
    internal fun fail(what: String, message: String?): Nothing {
        if (message?.startsWith(DeviceLostException.PREFIX) == true) {
            isLost = true
            throw DeviceLostException("$what: $message")
        }
        throw IllegalStateException("$what: $message")
    }

    // Open darkroom sessions: they use the native developer (context, pack), so it is destroyed only after the last one.
    // Guarded by the lock of this object, as [closed].
    private val sessions = HashSet<DarkroomSession>()
    private var closed = false

    /**
     * Closes the developer. Open [DarkroomSession]s fail from now on ("developer closed"); the native developer is
     * destroyed when the last of them is closed, so a session never uses a destroyed developer.
     */
    @Synchronized
    override fun close() {
        closed = true
        destroyIfUnused()
    }

    private fun destroyIfUnused() {
        if (closed && sessions.isEmpty() && handle != 0L) {
            nativeDestroy(handle)
            handle = 0L
        }
    }

    /** Called with the lock of this object held. */
    internal fun register(session: DarkroomSession) {
        sessions += session
    }

    @Synchronized
    internal fun release(session: DarkroomSession) {
        sessions -= session
        destroyIfUnused()
    }

    internal fun checkOpen(): Long = handle.takeIf { it != 0L && !closed } ?: throw IllegalStateException("developer closed")

    /** Open the development space for a DNG (shares context and pack with this developer). */
    /** [viewMeter], [viewMeterLimit], [zoom]: viewfinder meter value, limit and zoom as in [Request] (docs/22 §4). */
    /** [aspect]: format as [Output.aspect]; like the photo, the preview shows only the crop from [aspect], [zoom]. */
    /** [formatLongMm]: film format as [Output.formatLongMm]; grain and halation of the preview at the scale of the photo. */
    fun openDarkroom(dngPath: String, maxSize: Int = DarkroomSession.DEFAULT_SIZE, meter: Meter = Meter.CENTER,
                     viewMeter: Double? = null, zoom: Double = 1.0, aspect: Double = 0.0,
                     viewMeterLimit: Boolean = false, formatLongMm: Double = 36.0): DarkroomSession =
        DarkroomSession.open(this, dngPath, maxSize, meter, viewMeter ?: 0.0, viewMeterLimit, zoom, aspect, formatLongMm)

    companion object {
        init {
            NlgEngine.load()
        }

        /**
         * Long exposure (docs/25): first frame as DNG [refDng], further ones directly from the camera buffer
         * ([LongStack.add]), result with [LongStack.finish]. [trails]: light trails; [align]: align handheld.
         */
        fun longStack(refDng: String, trails: Boolean, align: Boolean): LongStack {
            val err = arrayOfNulls<String>(1)
            val h = nativeStackBegin(refDng, trails, align, err)
            check(h != 0L) { "stack: ${err[0]}" }
            return LongStack(h)
        }

        /** ICC profile of the output space (sRGB or Display P3), as JPEG and TIFF embed it. */
        fun iccProfile(displayP3: Boolean): ByteArray = nativeIccProfile(displayP3)

        @JvmStatic private external fun nativeIccProfile(displayP3: Boolean): ByteArray
        @JvmStatic private external fun nativeStackBegin(ref: String, trails: Boolean, align: Boolean, error: Array<String?>): Long
        @JvmStatic @JvmName("nativeStackAdd") internal external fun nativeStackAdd(h: Long, buffer: ByteBuffer, width: Int, height: Int, rowStride: Int,
                                                         black: FloatArray, white: Float): String?
        @JvmStatic @JvmName("nativeStackFinish") internal external fun nativeStackFinish(h: Long, out: String, error: Array<String?>): DoubleArray?
        @JvmStatic @JvmName("nativeStackDestroy") internal external fun nativeStackDestroy(h: Long)

        /** Result of a burst merge. */
        data class MergeResult(val width: Int, val height: Int, val frames: Int, val nEff: Double, val meanWeight: Double)

        /**
         * Burst merge in Bayer space (docs/04 §3, stage A): align DNGs of the same series to frame [ref] and merge,
         * result as a 16-bit DNG to [out]. Runs on the CPU, blocking (background thread).
         */
        fun merge(paths: List<String>, ref: Int, out: String): MergeResult {
            val error = arrayOfNulls<String>(1)
            val v = nativeMerge(paths.toTypedArray(), ref, out, error) ?: throw IllegalStateException("merge: ${error[0]}")
            return MergeResult(v[0].toInt(), v[1].toInt(), v[2].toInt(), v[3], v[4])
        }

        /**
         * Burst modes (docs/50 C1): shift every frame except [ref] globally onto frame [ref] and rewrite it in place.
         * Returns the shift per frame in raw pixels (dy, dx). CPU, blocking.
         */
        fun alignBurst(paths: List<String>, ref: Int): List<Pair<Int, Int>> {
            val error = arrayOfNulls<String>(1)
            val v = nativeAlignBurst(paths.toTypedArray(), ref, error) ?: throw IllegalStateException("burst alignment: ${error[0]}")
            return paths.indices.map { v[2 * it] to v[2 * it + 1] }
        }

        /** Result of an HDR merge (docs/16). */
        data class BracketResult(val width: Int, val height: Int, val frames: Int, val nEff: Double, val scale: Double,
                                 val baselineEv: Double, val minGhost: Double)

        /**
         * HDR merge of an exposure bracket (docs/16 M2) or series plus short frames (M3, [blendRef]: frame [ref] is
         * the merged series). [exposures]: exposure per frame (time × gain). Result as a 16-bit DNG with
         * BaselineExposure to [out]. CPU, blocking.
         */
        fun mergeBracket(paths: List<String>, exposures: List<Double>, ref: Int, out: String, blendRef: Boolean = false): BracketResult {
            val error = arrayOfNulls<String>(1)
            val v = nativeMergeBracket(paths.toTypedArray(), exposures.toDoubleArray(), ref, blendRef, out, error)
                ?: throw IllegalStateException("bracket merge: ${error[0]}")
            return BracketResult(v[0].toInt(), v[1].toInt(), v[2].toInt(), v[3], v[4], v[5], v[6])
        }

        /** Creates the developer (Vulkan without display). Throws if Vulkan is missing. */
        fun create(): Developer {
            val error = arrayOfNulls<String>(1)
            val h = nativeCreate(error)
            if (h == 0L) throw IllegalStateException("developer: ${error[0]}")
            return Developer(h)
        }

        @JvmStatic private external fun nativeCreate(error: Array<String?>): Long
        @JvmStatic private external fun nativeDestroy(handle: Long)
        @JvmStatic private external fun nativeWarmUp(handle: Long, pack: String, film: String, output: String): String?
        @JvmStatic private external fun nativeDevelop(
            handle: Long, dng: String, lookText: Array<String?>, lookValues: DoubleArray, meter: Int, settings: FloatArray?,
            fileOut: DoubleArray?, exif: ByteArray?, text: Array<String?>,
        ): DoubleArray?
        @JvmStatic private external fun nativeCopyRgba(handle: Long, buffer: ByteBuffer): Boolean
        @JvmStatic private external fun nativeCopyEncoded(handle: Long, dst: ByteArray): Boolean
        @JvmStatic private external fun nativeCopyEncodedDirect(handle: Long, buffer: ByteBuffer): Boolean
        @JvmStatic private external fun nativeCopyEncodedBitmap(handle: Long, bitmap: Bitmap): Boolean
        @JvmStatic private external fun nativeMerge(paths: Array<String>, ref: Int, out: String, error: Array<String?>): DoubleArray?
        @JvmStatic private external fun nativeAlignBurst(paths: Array<String>, ref: Int, error: Array<String?>): IntArray?
        @JvmStatic private external fun nativeMergeBracket(paths: Array<String>, exposures: DoubleArray, ref: Int, blendRef: Boolean,
                                                           out: String, error: Array<String?>): DoubleArray?
    }
}

/** Running long exposure (docs/25); not thread-safe, frames one after another. */
class LongStack internal constructor(private var handle: Long) : AutoCloseable {
    data class Info(val width: Int, val height: Int, val frames: Int, val meanShift: Double)

    var frames = 1
        private set

    /** Raw image (RAW_SENSOR, direct buffer), row stride in pixels, black level 2 × 2, white level. */
    fun add(buffer: ByteBuffer, width: Int, height: Int, rowStridePx: Int, black: FloatArray, white: Float) {
        check(handle != 0L) { "stack closed" }
        Developer.nativeStackAdd(handle, buffer, width, height, rowStridePx, black, white)?.let { error("stack: $it") }
        frames++
    }

    fun finish(out: String): Info {
        check(handle != 0L) { "stack closed" }
        val err = arrayOfNulls<String>(1)
        val v = Developer.nativeStackFinish(handle, out, err)
        handle = 0L
        v ?: error("stack: ${err[0]}")
        return Info(v[0].toInt(), v[1].toInt(), v[2].toInt(), v[3])
    }

    override fun close() {
        if (handle != 0L) Developer.nativeStackDestroy(handle)
        handle = 0L
    }
}

