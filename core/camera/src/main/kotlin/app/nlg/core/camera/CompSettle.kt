package app.nlg.core.camera

import android.hardware.camera2.CaptureResult

/**
 * Settling after a change of the exposure compensation (docs/16 §4.2): The raw statistics of the HDR auto mode
 * only count again once the camera has applied the new compensation and its AE has settled. Otherwise the
 * auto mode evaluates frames with the old exposure as if they had the new one, and the underexposure k oscillates.
 *
 * Settled: a result carries the new compensation and reports the AE as CONVERGED, LOCKED or FLASH_REQUIRED
 * (without state it counts as settled), at the latest [maxWaitMs] after the change. Thread-safe.
 */
class CompSettle(private val maxWaitMs: Long = MAX_WAIT_MS) {
    private var steps = 0
    private var pendingSinceMs = -1L  // < 0: settled

    /** Statistics only from frames from this sensor timestamp on (the first settled one). */
    @get:Synchronized var settledFromTs = 0L
        private set

    @get:Synchronized val settled: Boolean get() = pendingSinceMs < 0

    /** New compensation [steps] (camera steps) requested. */
    @Synchronized fun changed(steps: Int, nowMs: Long) {
        if (steps == this.steps) return
        this.steps = steps
        pendingSinceMs = nowMs
    }

    /**
     * Result of an auto-mode frame: timestamp, compensation in the result, AE state. true if the compensation
     * has settled with this frame.
     */
    @Synchronized fun result(ts: Long, resultSteps: Int?, aeState: Int?, nowMs: Long): Boolean {
        if (pendingSinceMs < 0) return false
        val converged = aeState == null || aeState == CaptureResult.CONTROL_AE_STATE_CONVERGED ||
            aeState == CaptureResult.CONTROL_AE_STATE_LOCKED || aeState == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED
        if (((resultSteps ?: 0) == steps && converged) || nowMs - pendingSinceMs >= maxWaitMs) {
            pendingSinceMs = -1L
            settledFromTs = ts
            return true
        }
        return false
    }

    /** May the statistics evaluate the frame with timestamp [ts]? */
    @Synchronized fun statsAllowed(ts: Long): Boolean = pendingSinceMs < 0 && ts >= settledFromTs

    companion object {
        const val MAX_WAIT_MS = 1_500L
    }
}
