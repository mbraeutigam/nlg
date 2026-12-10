package app.nlg.core.camera

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.Image
import android.media.ImageReader
import android.os.Process

/**
 * Evaluations of the raw frames in the ring buffer next to the viewfinder, moved out of [ViewfinderCamera]: statistics for the
 * HDR auto mode ([statsOf], docs/16 §4) and grid for the camera calibration ([calibSample], docs/22 §6.1). Each is computed
 * on its own thread; [shutdown] stops both when the camera closes.
 */
internal class RawSampling(
    /** Characteristics of the sensor that delivered the raw with this timestamp. */
    private val charsOf: (Long) -> CameraCharacteristics,
    /** Fallback for the white level: value of the logical camera, if the module gives none. */
    private val whiteLevel: Int,
    /** Ring buffer of the camera; read only under its lock. */
    private val ring: ArrayDeque<Image>,
    /** Capture data for the timestamp, if still there. */
    private val resultOf: (Long) -> TotalCaptureResult?,
    /** Viewfinder reader (size of the image crop); null after closing. */
    private val previewReader: () -> ImageReader?,
    private val isClosed: () -> Boolean,
    /** Consumer of the grid (camera calibration); re-read on every call because it is set at runtime. */
    private val onCalibRaw: () -> ((Long, FloatArray, Int, Int, ViewfinderCamera.ColorTags, DoubleArray) -> Unit)?,
    private val colorTagsOf: (CameraCharacteristics) -> ViewfinderCamera.ColorTags?,
    private val blackOf: (CaptureResult?, CameraCharacteristics) -> FloatArray,
) {
    /** Statistics of the newest evaluated raw frame; null until the first one. */
    @Volatile var rawStats: RawStats? = null
        private set
    /** Timestamp of the frame behind [rawStats]. */
    @Volatile var rawStatsTs = 0L
        private set

    // own thread, so that the computation holds neither the camera thread nor the ring lock
    private val calibWorker = java.util.concurrent.Executors.newSingleThreadExecutor()

    /**
     * Computes the camera calibration grid from the raw frame with timestamp [ts]; only at zoom ≈ 1. Even on
     * a module change it is assumed that the raw covers the viewfinder's image crop.
     */
    fun calibSample(ts: Long) {
        // Posted with a delay after close(): the calibration thread has ended (crash 2026-11-20)
        if (isClosed()) return
        val cb = onCalibRaw() ?: return
        val res = resultOf(ts) ?: return
        val preview = previewReader() ?: return
        val zoomRatio = if (android.os.Build.VERSION.SDK_INT >= 30) res.get(CaptureResult.CONTROL_ZOOM_RATIO) ?: 1f else 1f
        if (zoomRatio !in 0.95f..1.05f) return
        val ch = charsOf(ts)
        val tags = colorTagsOf(ch) ?: return
        val neutral = res.get(CaptureResult.SENSOR_NEUTRAL_COLOR_POINT)?.map { it.toDouble() }?.toDoubleArray() ?: return
        val cfa = ch.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT) ?: return
        val white = (res.get(CaptureResult.SENSOR_DYNAMIC_WHITE_LEVEL) ?: ch.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL) ?: return).toFloat()
        val black = blackOf(res, ch)
        val shadingMap = res.get(CaptureResult.STATISTICS_LENS_SHADING_CORRECTION_MAP)
        val active = ch.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return
        val (gw, gh) = RawCalibGrid.gridSize(preview.width, preview.height)
        // While the worker still computes, its row buffers are in use: skip this grid
        if (!calibBusy.compareAndSet(false, true)) return
        var handedOver = false
        try {
            // Under the ring lock copy only the necessary sensor rows; computation happens afterwards on the background thread
            val sampled = synchronized(ring) {
                val img = ring.firstOrNull { it.timestamp == ts } ?: return
                val w = img.width
                val h = img.height
                val ox = if (w == active.width()) 0 else active.left
                val oy = if (h == active.height()) 0 else active.top
                val region = RawCalibGrid.region(minOf(active.width(), w - ox), minOf(active.height(), h - oy), preview.width, preview.height)
                region[0] += ox; region[2] += ox; region[1] += oy; region[3] += oy
                val plane = img.planes[0]
                val buf = plane.buffer.asShortBuffer()
                val rowShorts = plane.rowStride / 2
                val ys = RawCalibGrid.quadRows(region, gh)
                // Reuse the row buffers of the last grid if rows and width are the same (about 1× per second, several MB)
                val rows = calibRows.takeIf { m -> m.size == ys.size && ys.all { y -> m[y]?.first?.size == w } }
                    ?: HashMap<Int, Pair<ShortArray, ShortArray>>(ys.size * 2).also { m ->
                        ys.forEach { y -> m[y] = ShortArray(w) to ShortArray(w) }
                        calibRows = m
                    }
                for (y in ys) {
                    val (a, b) = rows.getValue(y)
                    buf.position(y * rowShorts); buf.get(a, 0, w)
                    buf.position((y + 1) * rowShorts); buf.get(b, 0, w)
                }
                Triple(region, rows, intArrayOf(ox, oy))
            }
            val (region, rows, off) = sampled
            if (calibWorker.isShutdown) return
            // close() can come between the check and the hand-over: then discard instead of crashing
            calibWorker.execute { try {
                runCatching {
                    // Edge shading: gain of the lens shading map, bilinear at the point (u, v) of the crop
                    val shading: ((Int, Double, Double) -> Float)? = shadingMap?.let { m ->
                        { chan: Int, u: Double, v: Double ->
                            val ax = (region[0] - off[0] + u * (region[2] - region[0])) / active.width()
                            val ay = (region[1] - off[1] + v * (region[3] - region[1])) / active.height()
                            val fx = (ax * (m.columnCount - 1)).coerceIn(0.0, m.columnCount - 1.0)
                            val fy = (ay * (m.rowCount - 1)).coerceIn(0.0, m.rowCount - 1.0)
                            val x0 = fx.toInt().coerceAtMost(m.columnCount - 2).coerceAtLeast(0)
                            val y0 = fy.toInt().coerceAtMost(m.rowCount - 2).coerceAtLeast(0)
                            val tx = (fx - x0).toFloat()
                            val ty = (fy - y0).toFloat()
                            val x1 = minOf(x0 + 1, m.columnCount - 1)
                            val y1 = minOf(y0 + 1, m.rowCount - 1)
                            val top = m.getGainFactor(chan, x0, y0) * (1 - tx) + m.getGainFactor(chan, x1, y0) * tx
                            val bottom = m.getGainFactor(chan, x0, y1) * (1 - tx) + m.getGainFactor(chan, x1, y1) * tx
                            top * (1 - ty) + bottom * ty
                        }
                    }
                    val grid = RawCalibGrid.compute(region, gw, gh, rows, cfa, black, white, shading)
                    cb(ts, grid, gw, gh, tags, neutral)
                }.onFailure { android.util.Log.w("nlg.camera", "Camera calibration", it) }
            } finally {
                calibBusy.set(false)
            } }
            handedOver = true
        } catch (_: java.util.concurrent.RejectedExecutionException) {
        } finally {
            if (!handedOver) calibBusy.set(false)
        }
    }

    /** Calibration worker is computing; as long as that lasts, the row buffers [calibRows] belong to it. */
    private val calibBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    /** Reused row buffers of the calibration grid (quad row → rows y and y + 1); touched only by whoever has set [calibBusy]. */
    private var calibRows: HashMap<Int, Pair<ShortArray, ShortArray>> = HashMap()

    // Statistics on its own thread with low priority (docs/38 §13); a single thread keeps the order
    private val statsWorker = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "nlg-rawstats")
    }

    /**
     * Statistics of a raw frame ([RawStatsCalc]) at its actual exposure. On the camera thread
     * only the rows read are copied (the image can drop out of the ring buffer afterwards); computation and
     * setting ([rawStats], [rawStatsTs]) happen on [statsWorker], in frame order.
     */
    fun statsOf(img: Image) {
        val plane = img.planes[0]
        val buf = plane.buffer.asShortBuffer()
        val rowShorts = plane.rowStride / 2
        val w = img.width
        val ts = img.timestamp
        // At the actual exposure, not converted to the exposure without compensation (2026-11-21): HdrPolicy
        // backs out the applied compensation itself (appliedEv). With both it counted twice, and the
        // underexposure ran step by step up to the maximum (−3 EV).
        val ch = charsOf(ts)  // black and white level of the module that delivered the image
        // Per-channel black level and the dynamic white level of this frame, as the calibration grid uses them
        val res = resultOf(ts)
        val white = (res?.get(CaptureResult.SENSOR_DYNAMIC_WHITE_LEVEL)
            ?: ch.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL) ?: whiteLevel).toFloat()
        val black = blackOf(res, ch)
        if (statsWorker.isShutdown) return
        // If the worker is still computing, this statistics pass is skipped; otherwise the buffers belong to it until it finishes
        if (!statsBusy.compareAndSet(false, true)) return
        try {
            val rows = RawStatsCalc.sampledRows(img.height)
            val pairs = statsRows.takeIf { it.size == rows.size && it.firstOrNull()?.first?.size == w }
                ?: List(rows.size) { ShortArray(w) to ShortArray(w) }.also { statsRows = it }
            // Copy both raw rows of a quad grid in one go instead of reading them one by one from the ShortBuffer
            rows.forEachIndexed { k, y ->
                buf.position(y * rowShorts)
                buf.get(pairs[k].first, 0, w)
                buf.position((y + 1) * rowShorts)
                buf.get(pairs[k].second, 0, w)
            }
            statsWorker.execute {
                try {
                    rawStats = RawStatsCalc.compute(pairs, w, black, white)
                    rawStatsTs = ts
                } finally {
                    statsBusy.set(false)
                }
            }
        } catch (t: Throwable) {  // also RejectedExecutionException: close() came in between
            statsBusy.set(false)
            if (t !is java.util.concurrent.RejectedExecutionException) throw t
        }
    }

    /** Worker is computing right now; as long as that lasts, the row buffers [statsRows] belong to it. */
    private val statsBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    /** Reused row buffers of the statistics; touched only by whoever has set [statsBusy]. */
    private var statsRows: List<Pair<ShortArray, ShortArray>> = emptyList()

    /** On closing the camera: accept no new tasks. */
    fun shutdown() {
        calibWorker.shutdown()
        statsWorker.shutdown()
    }
}
