package app.nlg.core.camera

import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.MultiResolutionImageReader
import android.hardware.camera2.params.OutputConfiguration
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.view.Surface
import android.annotation.TargetApi

/**
 * Raw output of the camera (docs/29 §5): a simple raw reader or, where the logical camera can do it, a
 * [MultiResolutionImageReader]. With the simple reader at the size of the main sensor, the Pixel stays on the main module
 * (0.5× becomes 1×). The multi-resolution reader gets the raw of the currently active module at its size; which module
 * delivered an image is reported by the callback.
 */
class RawOutput private constructor(
    private val single: ImageReader?,
    private val multi: Any?,  // MultiResolutionImageReader (from API 31)
) : AutoCloseable {

    /** Target for capture requests. */
    val surface: Surface
        get() = single?.surface ?: (multi as MultiResolutionImageReader).surface

    /** Outputs for the session. */
    val outputs: List<OutputConfiguration>
        get() = single?.let { listOf(OutputConfiguration(it.surface)) } ?: multiOutputs()

    /** true: raw comes from the currently active module (multi-resolution). */
    val perModule: Boolean get() = multi != null

    @TargetApi(31)
    private fun multiOutputs(): List<OutputConfiguration> =
        OutputConfiguration.createInstancesForMultiResolutionOutput(multi as MultiResolutionImageReader).toList()

    /**
     * Callback per new image: the reader to fetch it from, and the module that delivered it (null = logical
     * camera or simple reader). null removes the callback.
     */
    fun setListener(listener: ((ImageReader, String?) -> Unit)?, handler: Handler) {
        if (single != null) {
            single.setOnImageAvailableListener(listener?.let { l -> ImageReader.OnImageAvailableListener { r -> l(r, null) } }, handler)
        } else if (Build.VERSION.SDK_INT >= 31) {
            setMultiListener(listener, handler)
        }
    }

    @TargetApi(31)
    private fun setMultiListener(listener: ((ImageReader, String?) -> Unit)?, handler: Handler) {
        val m = multi as MultiResolutionImageReader
        if (listener == null) {
            m.setOnImageAvailableListener(null, null)
            return
        }
        m.setOnImageAvailableListener({ r -> listener(r, runCatching { m.getStreamInfoForImageReader(r).physicalCameraId }.getOrNull()) },
            { handler.post(it) })
    }

    override fun close() {
        single?.close()
        if (Build.VERSION.SDK_INT >= 31) (multi as? MultiResolutionImageReader)?.close()
    }

    companion object {
        /**
         * Multi-resolution raw reader if the logical camera [ch] offers raw for several modules (API 31); otherwise null.
         */
        fun multiResolution(ch: CameraCharacteristics, maxImages: Int): RawOutput? {
            if (Build.VERSION.SDK_INT < 31) return null
            return runCatching {
                val map = ch.get(CameraCharacteristics.SCALER_MULTI_RESOLUTION_STREAM_CONFIGURATION_MAP) ?: return null
                if (ImageFormat.RAW_SENSOR !in map.outputFormats) return null
                val info = map.getOutputInfo(ImageFormat.RAW_SENSOR)
                if (info.map { it.physicalCameraId }.toSet().size < 2) return null
                RawOutput(null, MultiResolutionImageReader(info, ImageFormat.RAW_SENSOR, maxImages))
            }.getOrNull()
        }

        fun single(width: Int, height: Int, maxImages: Int): RawOutput =
            RawOutput(ImageReader.newInstance(width, height, ImageFormat.RAW_SENSOR, maxImages), null)
    }
}
