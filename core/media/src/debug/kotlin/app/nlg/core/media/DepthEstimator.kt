package app.nlg.core.media

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import app.nlg.core.models.ModelStore
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * Estimates relative depth from an image with the model Depth Anything V2 Small (Apache-2.0, docs/36), converted
 * to TFLite (lab/tools/convert_depth.py). Input NHWC, RGB, ImageNet-normalized; output inverse depth (larger = nearer).
 * The model is downloaded later ([ModelStore.DEPTH]); if it is missing, [create] returns null.
 *
 * Runs on the CPU or, with `create(gpu = true)`, on the GPU (LiteRT GPU delegate, Apache-2.0). The GPU applies only to the
 * viewfinder; a delegate belongs to the thread that creates it, and [estimate] must run on the same thread.
 * On the CPU the viewfinder and development share one instance ([shared]); [estimate] is synchronized for that.
 */
class DepthEstimator private constructor(private val interpreter: Interpreter,
                                         private val gpu: org.tensorflow.lite.gpu.GpuDelegate? = null) : AutoCloseable {
    /** Does the model run on the GPU (true) or on the CPU (false)? */
    val onGpu: Boolean get() = gpu != null

    private val inShape = interpreter.getInputTensor(0).shape()  // [1, H, W, 3]
    private val inH = inShape[1]
    private val inW = inShape[2]

    // Buffers for all calls: estimate never runs concurrently (synchronized, see [estimate])
    private val px = IntArray(inW * inH)
    private val inFloats = FloatArray(px.size * 3)
    private val input = ByteBuffer.allocateDirect(4 * inFloats.size).order(ByteOrder.nativeOrder())
    private var output: ByteBuffer? = null
    private var raw = FloatArray(0)

    /**
     * Depth map at the resolution of the model; [bitmap] of any size, is stretched. Synchronized: calls from
     * several threads run one after another (on the CPU about 550 ms per estimate). The returned map belongs to the
     * caller (own array).
     */
    @Synchronized
    fun estimate(bitmap: Bitmap): DepthMap {
        val scaled = Bitmap.createScaledBitmap(bitmap, inW, inH, true)
        scaled.getPixels(px, 0, inW, 0, 0, inW, inH)
        if (scaled !== bitmap) scaled.recycle()
        for (i in px.indices) {
            val p = px[i]
            inFloats[3 * i] = (((p shr 16) and 0xFF) / 255f - 0.485f) / 0.229f
            inFloats[3 * i + 1] = (((p shr 8) and 0xFF) / 255f - 0.456f) / 0.224f
            inFloats[3 * i + 2] = ((p and 0xFF) / 255f - 0.406f) / 0.225f
        }
        input.rewind()
        input.asFloatBuffer().put(inFloats)
        val outShape = interpreter.getOutputTensor(0).shape()
        val n = outShape.fold(1) { a, b -> a * b }
        val out = output?.takeIf { it.capacity() == 4 * n }
            ?: ByteBuffer.allocateDirect(4 * n).order(ByteOrder.nativeOrder()).also { output = it }
        out.rewind()
        interpreter.run(input, out)
        out.rewind()
        if (raw.size != n) raw = FloatArray(n)
        out.asFloatBuffer().get(raw)
        val oh = outShape[outShape.size - 2]
        val ow = outShape[outShape.size - 1]
        var lo = Float.MAX_VALUE
        var hi = -Float.MAX_VALUE
        for (v in raw) { if (v < lo) lo = v; if (v > hi) hi = v }
        val span = (hi - lo).takeIf { it > 1e-6f } ?: 1f
        return DepthMap(ow, oh, FloatArray(n) { (raw[it] - lo) / span })
    }

    /**
     * Releases interpreter and GPU delegate; call like [create] on the thread that created the delegate. Not
     * for the instance from [shared]: it lives as long as the process.
     */
    override fun close() {
        interpreter.close()
        gpu?.close()
    }

    companion object {
        private const val TAG = "nlg.depth"
        @Volatile private var sharedInstance: DepthEstimator? = null

        /**
         * Shared instance on the CPU for viewfinder and development: one interpreter instead of two for the same model. Created
         * on first use and never closed. null as long as the model is missing or does not start; then
         * the next call tries again.
         */
        fun shared(context: Context): DepthEstimator? =
            sharedInstance ?: synchronized(this) { sharedInstance ?: create(context)?.also { sharedInstance = it } }

        /**
         * null if the model is not loaded or does not start. With [gpu] it tries the GPU first and falls back to the
         * CPU if the device does not support it or the start fails. Developing photos (changing
         * threads) stays on the CPU with gpu = false.
         */
        fun create(context: Context, gpu: Boolean = false): DepthEstimator? {
            val store = ModelStore.get(context)
            if (!store.isReady(ModelStore.DEPTH)) return null
            return runCatching {
                val model = FileInputStream(store.fileOf(ModelStore.DEPTH)).channel.use { ch ->
                    ch.map(FileChannel.MapMode.READ_ONLY, 0, ch.size())
                }
                if (gpu) onGpu(model)?.let { return@runCatching it }
                DepthEstimator(Interpreter(model, Interpreter.Options().setNumThreads(4)))
            }.onFailure { Log.w(TAG, "Depth model does not start: ${it.message}") }.getOrNull()
        }

        /**
         * On the GPU if CompatibilityList supports the device and the start succeeds; otherwise null (then CPU). The
         * delegate belongs to the thread that creates it: call [create] with gpu = true only on the thread that afterwards also
         * calls [estimate].
         */
        private fun onGpu(model: java.nio.MappedByteBuffer): DepthEstimator? {
            val compat = org.tensorflow.lite.gpu.CompatibilityList()
            try {
                if (!compat.isDelegateSupportedOnThisDevice) {
                    Log.i(TAG, "Depth model: GPU not supported, CPU")
                    return null
                }
                val delegate = org.tensorflow.lite.gpu.GpuDelegate(compat.bestOptionsForThisDevice)
                return runCatching { DepthEstimator(Interpreter(model, Interpreter.Options().addDelegate(delegate)), delegate) }
                    .onFailure {
                        delegate.close()
                        Log.w(TAG, "Depth model: GPU does not start (${it.message}), CPU")
                    }.getOrNull()
            } finally {
                compat.close()
            }
        }
    }
}
