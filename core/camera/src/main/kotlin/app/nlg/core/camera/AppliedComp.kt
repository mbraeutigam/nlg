package app.nlg.core.camera

import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min

/**
 * Effective exposure compensation of the auto mode (docs/22 §6, 2026-11-24). The camera reports the requested
 * compensation immediately in the result, but its exposure only follows over a few frames and not 1:1 (Pixel: −1⅓ EV
 * had no effect, −2⅔ EV became −2.85 EV). The viewfinder therefore backs out the measured change in exposure
 * instead of the reported compensation, otherwise it flashes and pumps on every change.
 *
 * After a change of the compensation, the exposure change since the last frame before it counts as the effect for
 * [WINDOW_NS] (sensor time), limited to the range between the old effect, the new compensation and 0. After that the
 * effect stays put; further exposure changes are the auto mode itself (scene), which the viewfinder shows. Without
 * compensation the effect is exactly 0 again after the window. Thread-safe.
 */
class AppliedComp(private val windowNs: Long = WINDOW_NS) {
    private var comp = 0.0          // last reported compensation in EV
    private var lastExposure = Double.NaN
    private var lastTs = Long.MIN_VALUE
    private var baseExposure = Double.NaN  // exposure of the last frame before the change
    private var baseEv = 0.0               // effect at that point in time
    private var changeTs = Long.MIN_VALUE  // sensor time of the change; MIN_VALUE: none pending

    /** Last determined effect in EV (negative = darker, e.g. HDR; positive = brighter, brightening in the viewfinder). */
    @get:Synchronized var ev = 0.0
        private set

    /**
     * Frame with sensor timestamp [ts], exposure [exposure] (time × ISO, arbitrary scale) and reported
     * compensation [compEv]. Returns the effect of the compensation in this frame in EV.
     */
    @Synchronized fun update(ts: Long, exposure: Double, compEv: Double): Double {
        val c = if (compEv.isFinite()) compEv else 0.0
        if (ts < lastTs) return ev  // late report of an older frame: effect stays
        if (abs(c - comp) > 1e-6) {
            baseExposure = lastExposure
            baseEv = ev
            changeTs = ts
            comp = c
        }
        if (exposure > 0.0) {
            lastExposure = exposure
            lastTs = ts
        }
        if (changeTs != Long.MIN_VALUE && ts - changeTs >= windowNs) {
            changeTs = Long.MIN_VALUE
            if (comp == 0.0) ev = 0.0
        }
        if (changeTs != Long.MIN_VALUE) {
            ev = if (baseExposure > 0.0 && exposure > 0.0) {
                val lo = min(min(comp, baseEv), 0.0)
                val hi = max(max(comp, baseEv), 0.0)
                (baseEv + log2(exposure / baseExposure)).coerceIn(lo, hi)
            } else comp
        }
        return ev + 0.0  // + 0.0: no −0.0
    }

    companion object {
        /** For this long after a change, the exposure change counts as its effect (AE follows in ≈ 0.5 s). */
        const val WINDOW_NS = 1_500_000_000L
    }
}
