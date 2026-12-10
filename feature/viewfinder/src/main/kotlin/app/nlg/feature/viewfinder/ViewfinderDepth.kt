package app.nlg.feature.viewfinder

import android.content.Context
import android.os.SystemClock
import android.util.Log
import app.nlg.core.camera.CameraCapabilities
import app.nlg.core.engine.Viewfinder
import app.nlg.core.media.DepthEstimator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Depth estimation in the viewfinder on its own thread "nlg-depth" (a GPU delegate belongs to the thread that creates
 * it), for the bokeh (docs/35 K6) and for the modules that read the depth of the scene ([sceneDepth], e.g. haze).
 * Estimates the depth in a loop from the viewfinder's detection images and smooths it over time. The bokeh gets it
 * with lens ([lens]) and focus ([focus]), the modules as the depth of the scene. [ViewfinderController] decides on and
 * off; the loop ends by itself when neither [bokeh] nor [sceneDepth] needs it any more.
 */
internal class ViewfinderDepth(
    private val context: Context,
    private val scope: CoroutineScope,
    private val viewfinder: Viewfinder,
    private val bokeh: () -> ViewfinderBokeh?,
    private val sceneDepth: () -> Boolean,
    private val cameraInfo: () -> CameraCapabilities?,
    private val lens: (ViewfinderBokeh) -> FloatArray,
    private val focus: (CameraCapabilities) -> Pair<Float, Float>,
) {
    private val thread = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "nlg-depth") }
    private val dispatcher = thread.asCoroutineDispatcher()
    // Only on "nlg-depth". On the CPU the instance shared with development (do not close), with DEPTH_GPU its own.
    private var estimator: DepthEstimator? = null
    private var job: Job? = null

    /** The estimation loop is running. */
    val running: Boolean get() = job?.isActive == true

    /** Start the estimation loop (main thread). */
    fun start() {
        job = scope.launch(dispatcher) {
            // CPU (DEPTH_GPU = false): the GPU delegate (LiteRT) needs more than 5 minutes on the Pixel 11 Pro at the first
            // start (2026-11-10), so the bokeh would stay off that long. On the CPU an estimation takes about 550 ms.
            // The code for the GPU stays: with DEPTH_GPU = true the model runs there (delegate belongs to "nlg-depth").
            // On the CPU the viewfinder shares the model with development; while a depth is being computed there,
            // the estimation here waits (at most one estimation long), the blur keeps the old depth meanwhile.
            val est = estimator ?: (if (DEPTH_GPU) DepthEstimator.create(context, gpu = true)
                else DepthEstimator.shared(context))?.also {
                estimator = it
                Log.i(TAG, "Depth: model on " + (if (it.onGpu) "GPU" else "CPU"))
            }
                ?: run {
                    Log.w(TAG, "Depth: no depth model")
                    return@launch
                }
            val frame = java.nio.ByteBuffer.allocateDirect(Viewfinder.DETECT_SIZE * Viewfinder.DETECT_SIZE * 3)
            var smooth: FloatArray? = null
            var logged = 0L
            // Pixels and bitmap for all estimations of this run (the image size changes only rarely)
            var px = IntArray(0)
            var bmp: android.graphics.Bitmap? = null
            try {
                while (isActive) {
                    if (bokeh() == null && !sceneDepth()) break
                    val info = cameraInfo()
                    val size = viewfinder.takeDetectFrame(frame)
                    if (info == null || size == null) {
                        delay(30)
                        continue
                    }
                    val (w, h) = size
                    val t0 = SystemClock.elapsedRealtime()
                    if (px.size != w * h) px = IntArray(w * h)
                    frame.rewind()
                    for (i in px.indices) {
                        val r = frame.get().toInt() and 0xFF
                        val g = frame.get().toInt() and 0xFF
                        val bl = frame.get().toInt() and 0xFF
                        px[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
                    }
                    val image = bmp?.takeIf { it.width == w && it.height == h }
                        ?: android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888).also {
                            bmp?.recycle()
                            bmp = it
                        }
                    image.setPixels(px, 0, w, 0, 0, w, h)
                    val map = runCatching { est.estimate(image) }.onFailure { Log.w(TAG, "Depth in the viewfinder", it) }.getOrNull()
                        ?: continue
                    // Smoothing over time: the model delivers relative depth per image, otherwise the blur flickers.
                    // In place: setBokeh and setSceneDepth copy the values, the array stays here.
                    val prev = smooth
                    val depth = if (prev != null && prev.size == map.values.size) {
                        for (i in prev.indices) prev[i] = prev[i] + DEPTH_SMOOTHING * (map.values[i] - prev[i])
                        prev
                    } else map.values.copyOf()
                    smooth = depth
                    // The estimate blocks for about 550 ms: bokeh or the modules may have been switched off or changed meanwhile
                    if (!isActive) break
                    val scene = sceneDepth()
                    if (scene) viewfinder.setSceneDepth(depth, map.width, map.height)
                    val current = bokeh()
                    if (current == null && !scene) break
                    if (current != null) {
                        val (fu, fv) = focus(info)
                        viewfinder.setBokeh(lens(current), depth, map.width, map.height, fu, fv)
                    }
                    val now = SystemClock.elapsedRealtime()
                    if (now - logged > 5_000) {
                        logged = now
                        Log.d(TAG, "Depth ${map.width}×${map.height} in ${now - t0} ms (bokeh ${current != null}, " +
                            "scene $scene)")
                    }
                    // Rest as long as the estimate took, so the loop is busy at most half the time. A CPU estimate is
                    // slower than the detect rate, so back to back it kept four cores busy next to the preview thread.
                    delay(now - t0)
                }
            } finally {
                bmp?.recycle()
            }
        }
    }

    /** Stop the estimation loop; the model stays loaded. */
    fun stop() {
        job?.cancel()
        job = null
    }

    /** Viewfinder ends: release the model on its thread (after a running estimation), end the thread. */
    fun release() {
        // The shared instance (CPU) stays open, it belongs to the process
        thread.execute { if (DEPTH_GPU) estimator?.close(); estimator = null }
        thread.shutdown()
    }

    private companion object {
        const val TAG = "nlg.viewfinder"
        /** Depth model in the viewfinder on the GPU; off because the GPU delegate needs over 5 minutes at the first start on the Pixel (see start). */
        const val DEPTH_GPU = false
        /** Share of the new image when smoothing the depth over time. */
        const val DEPTH_SMOOTHING = 0.5f
    }
}
