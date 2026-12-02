package app.nlg.feature.viewfinder

/**
 * Quality tiers of the viewfinder (docs/07 §9). The film tables and the grain always stay on; downgrading happens
 * in this order: adjacency effects off → smaller surface (the display controller scales up for free) →
 * halation off and half surface.
 */
enum class QualityTier(val adjacency: Float, val halation: Float, val surfaceScale: Float) {
    L0(1f, 1f, 1f),
    L1(0f, 1f, 1f),
    L2(0f, 1f, 0.75f),
    L3(0f, 0f, 0.5f),
}

/**
 * What the viewfinder computes: tier of the regulation ([QualityTier]) and switch "HQ-Vorschau im Sucher" (HQ preview in the viewfinder) (docs/09 §4.1).
 * Off takes precedence: adjacency effects and halation stay off, regardless of the tier; lateral CA, bloom and light sources
 * are switched off additionally by the engine ([hq], Viewfinder.setHqPreview). The surface still follows the tier, the regulation may
 * therefore shrink it. Film tables and grain always stay on.
 */
data class PreviewEffects(val hq: Boolean, val adjacency: Float, val halation: Float, val surfaceScale: Float) {
    companion object {
        fun of(tier: QualityTier, hq: Boolean): PreviewEffects = PreviewEffects(
            hq = hq,
            adjacency = if (hq) tier.adjacency else 0f,
            halation = if (hq) tier.halation else 0f,
            surfaceScale = tier.surfaceScale,
        )
    }
}

/**
 * Controller for the quality tier: observes late frames and the thermal reserve.
 * - Late (counted by the engine) is a frame whose distance to the previous displayed one is over 1.5 camera intervals,
 *   and every frame while the viewfinder in the last window of 1 s needed on average over 1.08 camera intervals per frame
 *   (Pixel, L1: 40 ms at 33.3 ms, 27 fps). The duration of a single frame is not suitable: at 30 fps it takes
 *   31–34 ms even without load, the earlier rule "over 30 ms" thus needlessly downgraded to L3 in normal operation.
 * - Down when for 1.5 s more than 15 % of the frames are late, the thermal forecast is ≥ [HOT_HEADROOM]
 *   (getThermalHeadroom, 1.0 = heavy throttling; formerly 0.85: the emulator permanently reports 0.90 and downgraded at
 *   18–24 ms per frame to L3, Pixel round 3) or the system
 *   reports at least "moderate" heat; with "severe" immediately to L3.
 * - Up only after [upAfterMs] with under 3 % late frames and reserve < 0.7. How much reserve a tier has,
 *   the frame time does not show (the GPU clock follows the load); therefore the controller learns: if it has to go
 *   down again within [UP_FAILED_MS] after upgrading, the wait time doubles (up to [UP_AFTER_MAX_MS]); if
 *   a tier holds after upgrading, it halves again. This way it does not oscillate every 10 s.
 * - During a photo development ([update] with busy) and [HOLD_AFTER_BUSY_MS] afterwards neither down nor up: the
 *   stutters then come from the development, and every tier change rebuilds the surface (itself a stutter).
 * Pure logic without Android dependency; the time comes from outside.
 */
class QualityGovernor {
    var tier: QualityTier = QualityTier.L0
        private set

    private var overloadedSince = -1L
    private var relaxedSince = -1L
    private var lastChange = 0L
    private var holdUntil = -1L
    private var lastUp = -1L
    private var upConfirmed = true

    /** Wait time before the next upgrade (learns, see above). */
    var upAfterMs = UP_AFTER_MS
        private set

    enum class Thermal { NONE, MODERATE, SEVERE }

    /**
     * New measurement: [lateShare] share of late frames since the last call, [busy] a development ran since
     * the last call or is still running, [hq] the switch "HQ-Vorschau im Sucher" (HQ preview in the viewfinder) (off: L1 is skipped, see
     * [stepDown]). Returns the new tier if it changes, otherwise null.
     */
    fun update(nowMs: Long, lateShare: Double, headroom: Float? = null, thermal: Thermal = Thermal.NONE,
               busy: Boolean = false, hq: Boolean = true): QualityTier? {
        if (thermal == Thermal.SEVERE && tier != QualityTier.L3) return change(QualityTier.L3, nowMs)
        if (busy) holdUntil = nowMs + HOLD_AFTER_BUSY_MS
        if (nowMs < holdUntil) {  // development: discard measurement, restart deadlines
            overloadedSince = -1L
            relaxedSince = -1L
            return null
        }
        if (!upConfirmed && nowMs - lastUp >= UP_FAILED_MS) {  // upgrade held
            upConfirmed = true
            upAfterMs = maxOf(UP_AFTER_MS, upAfterMs / 2)
        }
        val hot = (headroom != null && headroom >= HOT_HEADROOM) || thermal == Thermal.MODERATE
        val overloaded = lateShare > SLOW_SHARE || hot
        val relaxed = lateShare < RELAXED_SLOW_SHARE && (headroom == null || headroom < 0.7f) && thermal == Thermal.NONE
        overloadedSince = if (overloaded) (if (overloadedSince < 0) nowMs else overloadedSince) else -1L
        relaxedSince = if (relaxed) (if (relaxedSince < 0) nowMs else relaxedSince) else -1L
        val down = stepDown(tier, hq)
        if (overloaded && nowMs - overloadedSince >= DOWN_AFTER_MS && nowMs - lastChange >= DOWN_AFTER_MS &&
            down != null
        ) return change(down, nowMs)
        val up = stepUp(tier, hq)
        if (relaxed && nowMs - relaxedSince >= upAfterMs && nowMs - lastChange >= upAfterMs &&
            up != null
        ) return change(up, nowMs)
        return null
    }

    private fun change(to: QualityTier, nowMs: Long): QualityTier {
        if (to.ordinal < tier.ordinal) {
            lastUp = nowMs
            upConfirmed = false
        } else if (!upConfirmed && nowMs - lastUp < UP_FAILED_MS) {  // upgrade did not hold
            upConfirmed = true
            upAfterMs = minOf(UP_AFTER_MAX_MS, upAfterMs * 2)
        }
        tier = to
        lastChange = nowMs
        overloadedSince = -1L
        relaxedSince = -1L
        return to
    }

    companion object {
        /**
         * Next tier downward that really saves something with [hq]; null = none. With HQ off L1 is like L0 (the
         * adjacency effects are already missing), so it goes from L0 directly to L2.
         */
        fun stepDown(from: QualityTier, hq: Boolean): QualityTier? =
            QualityTier.entries.drop(from.ordinal + 1).firstOrNull { !same(it, from, hq) }

        /**
         * Next tier upward that changes something with [hq], and of those the highest equivalent (with HQ off from L2
         * directly to L0); null = none.
         */
        fun stepUp(from: QualityTier, hq: Boolean): QualityTier? {
            val next = QualityTier.entries.take(from.ordinal).lastOrNull { !same(it, from, hq) } ?: return null
            return QualityTier.entries.take(next.ordinal + 1).first { same(it, next, hq) }
        }

        private fun same(a: QualityTier, b: QualityTier, hq: Boolean) = PreviewEffects.of(a, hq) == PreviewEffects.of(b, hq)

        const val DOWN_AFTER_MS = 1_500L
        const val UP_AFTER_MS = 10_000L
        /** If the tier falls again this soon after upgrading, it was too early. */
        const val UP_FAILED_MS = 20_000L
        const val UP_AFTER_MAX_MS = 160_000L
        const val SLOW_SHARE = 0.15
        /** Thermal forecast from which alone the tier is downgraded (below it the beat decides). */
        const val HOT_HEADROOM = 0.95f
        const val RELAXED_SLOW_SHARE = 0.03
        /** This long after the end of a development no tier changes. */
        const val HOLD_AFTER_BUSY_MS = 3_000L
    }
}

/** Frame rate after interaction: 30 fps, after 10 s without interaction 15 fps (docs/07 §9). */
class IdleRate(private val idleAfterMs: Long = 10_000L) {
    @Volatile private var lastActivity = 0L

    fun activity(nowMs: Long) {
        lastActivity = nowMs
    }

    fun fps(nowMs: Long): Int = if (nowMs - lastActivity >= idleAfterMs) 15 else 30
}
