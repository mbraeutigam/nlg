package app.nlg.core.camera

import kotlin.math.max

/**
 * Experience-based lower bound of the HDR underexposure (docs/16 §4.2, 2026-11-24). On the Pixel the headroom of the
 * highlights from the statistics underestimates the need (the AE does not follow small compensations 1:1): The auto mode lowered the
 * underexposure on a steady device 3 → 2 → 1 → 0, at 0 the lamp blew out, k jumped to 3, every 10 s from the start, and
 * the viewfinder pumped. If a decrease leads back to an increase within [FAIL_MS], the level before that decrease
 * counts as the lower bound until the device is moved or [HOLD_MS] have passed. Not thread-safe (viewfinder clock).
 */
class UnderFloor {
    private var lowerFrom = 0.0
    private var lowerMs = Long.MIN_VALUE / 2
    private var floorMs = Long.MIN_VALUE / 2

    /** Currently counts as the lower bound in EV (0 = none). */
    var floor = 0.0
        private set

    /** [k] at the lower bound, after which it lapses on movement ([moved]) or after [HOLD_MS]. */
    fun apply(k: Double, now: Long, moved: Boolean): Double {
        if (moved || now - floorMs >= HOLD_MS) floor = 0.0
        return max(k, floor)
    }

    /** The underexposure was changed from [from] to [to]. */
    fun changed(from: Double, to: Double, now: Long) {
        if (to < from) {
            lowerFrom = from
            lowerMs = now
        } else if (to > from && now - lowerMs < FAIL_MS) {
            floor = max(floor, lowerFrom)
            floorMs = now
        }
    }

    fun reset() {
        floor = 0.0
        lowerFrom = 0.0
        lowerMs = Long.MIN_VALUE / 2
        floorMs = Long.MIN_VALUE / 2
    }

    companion object {
        /** For this short a time after a decrease, an increase counts as a consequence of the decrease. */
        const val FAIL_MS = 5_000L
        /** For this long the lower bound applies on a steady device. */
        const val HOLD_MS = 60_000L
    }
}
