package app.nlg.core.media

import android.content.Context
import android.graphics.Bitmap

/**
 * Release stub of the depth estimator. The release build has no bokeh (EngineFeatures.BOKEH) and does not ship
 * LiteRT, so the depth model is never available here: [create] and [shared] always return null. The API matches the
 * debug implementation (src/debug), so the callers compile unchanged.
 */
class DepthEstimator private constructor() : AutoCloseable {
    /** Never true: there is no instance in release. */
    val onGpu: Boolean get() = false

    /** Not reachable: [create] and [shared] never return an instance. */
    fun estimate(bitmap: Bitmap): DepthMap = throw UnsupportedOperationException("depth model not available in release")

    override fun close() = Unit

    companion object {
        /** Always null: no depth model in release. */
        fun shared(context: Context): DepthEstimator? = null

        /** Always null: no depth model in release. */
        fun create(context: Context, gpu: Boolean = false): DepthEstimator? = null
    }
}
