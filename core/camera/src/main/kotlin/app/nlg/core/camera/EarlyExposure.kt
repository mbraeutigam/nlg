package app.nlg.core.camera

/**
 * Early exposure report to the viewfinder (docs/22 §6): The viewfinder image often arrives before its complete
 * capture result. So that the viewfinder still knows the exposure of exactly this frame without waiting for it,
 * it is reported earlier:
 * - requests with fixed exposure (AE off): already at the start of the exposure, from the request;
 * - otherwise from a partial result, as soon as time and ISO (and, if the camera reports it, the boost) are in it.
 * The complete result replaces the early report. Use only on the camera thread.
 */
class EarlyExposure(private val capacity: Int = 32) {
    private val tsByFrame = object : LinkedHashMap<Long, Long>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Long>?) = size > capacity
    }

    /** Start of the exposure of frame [frameNumber] with sensor timestamp [ts] (onCaptureStarted). */
    fun started(frameNumber: Long, ts: Long) {
        tsByFrame[frameNumber] = ts
    }

    /** Sensor timestamp of the frame; null = unknown (start not seen or already evicted). */
    fun timestampOf(frameNumber: Long): Long? = tsByFrame[frameNumber]

    companion object {
        /**
         * Exposure from a partial result or a request, or null if something is missing. Without a boost value only
         * if the camera reports no boost ([boostSupported] = false); otherwise the value could be off by the boost.
         */
        fun exposureOf(timeNs: Long?, iso: Int?, boost: Int?, boostSupported: Boolean): Double? {
            if (timeNs == null || iso == null || timeNs <= 0 || iso <= 0) return null
            if (boost == null && boostSupported) return null
            return ExposureReport.exposure(timeNs, iso, boost ?: 100)
        }
    }
}
