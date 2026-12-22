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
 * Runs on the CPU (LiteRT). The viewfinder and development share one instance ([shared]); [estimate] is synchronized
 * for that.
 */
class DepthEstimator private constructor(private val interpreter: Interpreter) : AutoCloseable {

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

    /** Releases the interpreter. Not for the instance from [shared]: it lives as long as the process. */
    override fun close() {
        interpreter.close()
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

        /** null if the model is not loaded or does not start. */
        fun create(context: Context): DepthEstimator? {
            val store = ModelStore.get(context)
            if (!store.isReady(ModelStore.DEPTH)) return null
            return runCatching {
                val model = FileInputStream(store.fileOf(ModelStore.DEPTH)).channel.use { ch ->
                    ch.map(FileChannel.MapMode.READ_ONLY, 0, ch.size())
                }
                DepthEstimator(Interpreter(model, Interpreter.Options().setNumThreads(4)))
            }.onFailure { Log.w(TAG, "Depth model does not start: ${it.message}") }.getOrNull()
        }
    }
}
