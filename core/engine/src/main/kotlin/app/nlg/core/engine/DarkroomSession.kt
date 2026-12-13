package app.nlg.core.engine

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Development space (docs/12 M5): a DNG as a preview image. [setLook] bakes (film, output, light, filters,
 * aging, cross), [render] only sets controls and draws. Blocking; do not use at the same time as the developer
 * (same Vulkan context).
 */
class DarkroomSession private constructor(private val developer: Developer, private var handle: Long) : AutoCloseable {

    /**
     * [width] × [height]: preview image, cropped to the format of the photo; [sceneWidth] × [sceneHeight]: whole
     * image without crop (both before rotating).
     */
    data class Info(val width: Int, val height: Int, val orientation: Int, val measuredCctK: Double, val lookCctK: Double,
                    val status: String, val sceneWidth: Int = width, val sceneHeight: Int = height)

    /** Pixel buffer of the preview image (RGBA, sRGB), reused until the size changes ([setFormat]). */
    val pixels: ByteBuffer
        get() {
            val i = info()
            val size = i.width * i.height * 4
            return buffer?.takeIf { it.capacity() == size }
                ?: ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder()).also { buffer = it }
        }
    private var buffer: ByteBuffer? = null

    /**
     * Other format of the photo, as [Developer.Output.aspect] and [Developer.Output.formatLongMm]. True if it differs:
     * then [setLook] is needed before the next [render], and [openDetail] before the next [renderDetail].
     */
    @Synchronized
    fun setFormat(aspect: Double, formatLongMm: Double): Boolean =
        synchronized(developer) { nativeSetFormat(checkGpu(), aspect, formatLongMm) }

    @Synchronized
    fun setLook(packDirectory: String, film: String, output: String, cctK: Double = 0.0, filters: List<String> = emptyList(),
                aging: String? = null, cross: Boolean = false, exposureIndex: Double = 0.0, adjust: String? = null) {
        synchronized(developer) {
            val look = NativeLook(packDirectory, film, output, cctK, exposureIndex, filters, aging, cross, adjust)
            nativeSetLook(checkGpu(), look.text, look.values)?.let { developer.fail("look", it) }
        }
    }

    @Synchronized
    fun info(): Info {
        val text = arrayOfNulls<String>(1)
        val v = nativeInfo(checkOpen(), text) ?: throw IllegalStateException("darkroom closed")
        return Info(v[0].toInt(), v[1].toInt(), v[2].toInt(), v[3], v[4], text[0].orEmpty(), v[5].toInt(), v[6].toInt())
    }

    /** Defaults of the current look (for reset and the origin of each value). */
    @Synchronized
    fun defaults(): Viewfinder.FilmSettings {
        return Viewfinder.FilmSettings.fromEngineArray(nativeDefaults(checkOpen()))
    }

    /** Multiple exposure (docs/26 §6): develop earlier partial exposures (DNG paths) once; apply to every look. */
    @Synchronized
    fun addExposures(paths: List<String>) {
        synchronized(developer) {
            nativeAddExposures(checkGpu(), paths.toTypedArray())?.let { developer.fail("exposures", it) }
        }
    }

    /**
     * Named input [input] of module [module] like [Viewfinder.setModuleInputs], e.g. weighting (NaN = evEach)
     * and position of the earlier exposure (matrix row by row, offset in fractions of the long side). Also applies to every
     * later look. Unknown module, unknown input, wrong number of values or an input with
     * `set_by: engine`: [IllegalArgumentException].
     */
    @Synchronized
    fun setModuleInputs(module: String, input: String, values: FloatArray) {
        require(nativeSetModuleInputs(checkOpen(), module, input, values)) {
            "module input $module.$input (${values.size})"
        }
    }

    /** Draws with the controls (null = defaults) into [pixels]. */
    @Synchronized
    fun render(settings: Viewfinder.FilmSettings?): ByteBuffer {
        val s = settings?.toEngineArray()
        val buf = pixels
        synchronized(developer) {
            nativeRender(checkGpu(), s, buf)?.let { developer.fail("render", it) }
        }
        buf.rewind()
        return buf
    }

    /** Zoom: size of the whole image at full resolution and of the crop (each before rotating). */
    data class Detail(val fullWidth: Int, val fullHeight: Int, val width: Int, val height: Int)

    private var detailBuffer: ByteBuffer? = null

    /**
     * Zoom: prepare crop [width] × [height] at full resolution. Develops the raw completely the first time
     * (about 1–2 s). Not with bokeh or multiple exposure (error).
     */
    @Synchronized
    fun openDetail(width: Int, height: Int): Detail {
        val v = IntArray(4)
        synchronized(developer) {
            nativeOpenDetail(checkGpu(), width, height, v)?.let { developer.fail("detail", it) }
        }
        val d = Detail(v[0], v[1], v[2], v[3])
        if (detailBuffer?.capacity() != d.width * d.height * 4)
            detailBuffer = ByteBuffer.allocateDirect(d.width * d.height * 4).order(ByteOrder.nativeOrder())
        return d
    }

    /**
     * Draw the crop with its corner as close as possible to [x], [y] (full resolution, before rotating) with the controls.
     * Returns the pixels (RGBA, sRGB, size from [openDetail]) and the actual corner (clamped at the image edge).
     */
    @Synchronized
    fun renderDetail(settings: Viewfinder.FilmSettings?, x: Int, y: Int): Pair<ByteBuffer, IntArray> {
        val buf = detailBuffer ?: throw IllegalStateException("detail not open")
        val s = settings?.toEngineArray()
        val origin = IntArray(2)
        synchronized(developer) {
            nativeRenderDetail(checkGpu(), s, x, y, buf, origin)?.let { developer.fail("detail", it) }
        }
        buf.rewind()
        return buf to origin
    }

    @Synchronized
    override fun close() {
        if (handle == 0L) return
        nativeClose(handle)
        handle = 0L
        developer.release(this)  // destroys a closed developer after its last session
    }

    private fun checkOpen(): Long = handle.takeIf { it != 0L } ?: throw IllegalStateException("darkroom closed")

    /** For calls on the GPU, inside synchronized(developer): the session and the developer must be open. */
    private fun checkGpu(): Long = checkOpen().also { developer.checkOpen() }

    companion object {
        /** Long side of the preview image (≈ 3 MP at 4:3 would be 2000; goal ≤ 100 ms per control, 04 §8). */
        const val DEFAULT_SIZE = 1600

        init {
            NlgEngine.load()
        }

        internal fun open(dev: Developer, dngPath: String, maxSize: Int, meter: Developer.Meter, viewMeter: Double,
                          viewMeterLimit: Boolean, zoom: Double, aspect: Double = 0.0,
                          formatLongMm: Double = 36.0): DarkroomSession {
            val error = arrayOfNulls<String>(1)
            return synchronized(dev) {
                val h = nativeOpen(dev.checkOpen(), dngPath, maxSize, meter.ordinal, viewMeter, viewMeterLimit, zoom, aspect,
                    formatLongMm, error)
                if (h == 0L) dev.fail("darkroom", error[0])
                DarkroomSession(dev, h).also(dev::register)
            }
        }

        @JvmStatic private external fun nativeOpen(dev: Long, dng: String, maxSize: Int, meter: Int, viewMeter: Double,
                                                   viewMeterLimit: Boolean, zoom: Double, aspect: Double,
                                                   formatLongMm: Double, error: Array<String?>): Long
        @JvmStatic private external fun nativeClose(handle: Long)
        @JvmStatic private external fun nativeSetFormat(handle: Long, aspect: Double, formatLongMm: Double): Boolean
        @JvmStatic private external fun nativeSetLook(handle: Long, lookText: Array<String?>, lookValues: DoubleArray): String?
        @JvmStatic private external fun nativeInfo(handle: Long, text: Array<String?>): DoubleArray?
        @JvmStatic private external fun nativeDefaults(handle: Long): FloatArray
        @JvmStatic private external fun nativeAddExposures(h: Long, paths: Array<String>): String?
        @JvmStatic private external fun nativeSetModuleInputs(h: Long, module: String, input: String,
                                                              values: FloatArray): Boolean
        @JvmStatic private external fun nativeRender(handle: Long, settings: FloatArray?, buffer: ByteBuffer): String?
        @JvmStatic private external fun nativeOpenDetail(handle: Long, width: Int, height: Int, size: IntArray): String?
        @JvmStatic private external fun nativeRenderDetail(handle: Long, settings: FloatArray?, x: Int, y: Int, buffer: ByteBuffer,
                                                           origin: IntArray): String?
    }
}
