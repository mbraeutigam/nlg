package app.nlg.core.camera

/**
 * Selection of the series from the ring buffer (zero shutter lag, docs/04 §3) as a pure function over the timestamps,
 * so that it can be tested without a camera.
 */
internal object BurstPick {
    /**
     * [keep]: indices (ring order) of the frames for the series, oldest first; the last one is the
     * trigger frame. [otherModule]: number of selected frames that belong to a different module and are dropped
     * (not in [keep]). The caller releases all indices outside [keep].
     */
    data class Pick(val keep: List<Int>, val otherModule: Int)

    /**
     * The newest [count] frames from timestamp [from] (older ones are stale, see ViewfinderCamera.ringFrom), of which
     * only those from the trigger frame's module: on a module change, size and optics do not match.
     */
    fun pick(timestamps: List<Long>, count: Int, from: Long, moduleOf: (Long) -> String?): Pick {
        val picked = timestamps.indices.filter { timestamps[it] >= from }.takeLast(count.coerceAtLeast(0))
        val last = picked.lastOrNull()?.let { moduleOf(timestamps[it]) }
        val (same, other) = picked.partition { moduleOf(timestamps[it]) == last }
        return Pick(same, other.size)
    }

    /** Memory budget of the raw ring buffer (16 bit per pixel); large sensors get fewer frames. */
    const val RING_BUDGET_BYTES = 300L * 1024 * 1024

    /**
     * Ring buffer size for [requested] frames of [rawPixels] pixels each: at most [budgetBytes], at least 2.
     * [requested] ≤ 1 (ring off) and unknown size ([rawPixels] ≤ 0) stay unchanged.
     */
    fun ringFrames(requested: Int, rawPixels: Long, budgetBytes: Long = RING_BUDGET_BYTES): Int {
        if (requested <= 1 || rawPixels <= 0) return requested
        val fit = budgetBytes / (rawPixels * 2)
        return minOf(requested.toLong(), maxOf(2L, fit)).toInt()
    }
}
