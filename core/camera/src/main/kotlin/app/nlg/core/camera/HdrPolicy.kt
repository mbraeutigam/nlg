package app.nlg.core.camera

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sqrt
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** "HDR" setting (docs/16 §4). */
enum class HdrSetting { AUTO, SERIES, SERIES_HIGHLIGHTS, BRACKET, OFF }

/** Methods of HDR capture (docs/16 §3). */
enum class HdrMethod { SINGLE, SERIES, SERIES_HIGHLIGHTS, BRACKET }

/**
 * Statistics of the newest raw frame (docs/16 §4): fraction of pixels in the brightest channel above 90 % of the white level,
 * 0.1 % and 99.9 % quantile of the brightness (0 … 1 = white level). [median]: median at the actual exposure (with
 * compensation), for the night weight; NaN = unknown. [peak]: 99.9 % quantile of the brightest channel, for the headroom until
 * clipping (like [clippedShare]; with colored light red lies far above the mean); NaN = unknown, then [high] applies.
 */
data class RawStats(val clippedShare: Double, val low: Double, val high: Double, val median: Double = Double.NaN,
                    val peak: Double = Double.NaN) {
    /** Brightest point for the headroom until clipping: [peak], otherwise [high]. */
    val headroomHigh: Double get() = if (peak.isFinite() && peak > 0.0) peak else high
}

/** What the camera should do for a capture. evs: exposures of the frames after the trigger relative to the reference exposure. */
data class HdrPlan(
    val method: HdrMethod,
    /** M1: expose this many EV lower (exposure compensation of the continuous request), 0 … MAX_UNDER_EV. */
    val underEv: Double = 0.0,
    /** M1/M3: number of frames in the series. */
    val frames: Int = 1,
    /** M2: exposure bracket; M3: the short frames. */
    val evs: List<Double> = emptyList(),
    /** M1 at night: this many frames after the trigger in addition to those of the ring buffer. */
    val trailing: Int = 0,
)

/** Automatic choice of the method (docs/16 §4); starting values, to be checked on the Pixel. */
object HdrPolicy {
    const val CLIP_SHARE = 0.001          // from 0.1 % clipped highlights on, highlight protection is worthwhile
    const val CLIP_LEVEL = 0.9            // clipped from 90 % of the white level (like RawStats.clippedShare)
    const val HEADROOM_RESERVE_EV = 1.0 / 3.0  // this much headroom until clipping remains when the underexposure decreases
    const val MAX_UNDER_EV = 3.0
    const val NOISE_TOLERANCE = 0.95      // noise limit: series reaches at least 95 % of the single-frame signal-to-noise ratio (compensates rounded N)
    const val MAX_FRAMES = 12
    const val SHAKE_RAD_S = 0.35          // above this the device counts as moving
    const val SHAKE_OFF_RAD_S = 0.25      // below this a moving device counts as steady again
    const val SETTLE_DOWN_EV = 2.0 / 3.0  // this much less underexposure before it goes back
    const val REBOUND_MS = 5_000L         // brightening: not again for this long after a decrease or underexposure
    const val STILL_HOLD_MS = 30_000L     // after more underexposure, not less for this long (steady device)
    const val MAX_DOWN_EV = 1.0           // less underexposure by at most this much per change
    const val MAX_BRIGHT_EV = 2.0         // brightening of dark scenes via the camera by at most this much
    const val TRIPOD_RAD_S = 0.02         // below this counts as tripod
    const val SENSOR_RANGE_EV = 11.0      // range of one frame (12 bit, read noise), rough
    // Smoothing with spacing (docs/16 §4.2): large range from sensor + 2 EV, back to the series only 1 EV below;
    // tripod from TRIPOD_RAD_S, handheld again only above TRIPOD_OFF_RAD_S
    const val RANGE_ON_EV = SENSOR_RANGE_EV + 2.0
    const val RANGE_OFF_EV = RANGE_ON_EV - 1.0
    const val TRIPOD_OFF_RAD_S = 0.04
    // Night weight: night begins at SNR 8 at the median, at SNR 2 it is full
    const val SNR_DAY = 8.0
    const val SNR_NIGHT = 2.0
    /** Night weight from which "HDR off" also captures a series ([nightSeries]). */
    const val NIGHT_SERIES_MIN = 0.1
    /** Below this the night series ends again (hysteresis; at the threshold the display jumped every second). */
    const val NIGHT_SERIES_OFF = 0.05
    const val NIGHT_TRAILING = 6  // trailing frames at full night (ring buffer 6 + 6 = 12)
    /** New method only once it has been wanted for this long (display and exposure do not jump back and forth). */
    const val SWITCH_MS = 1_500L

    /**
     * [ring]: raw ring buffer is running (tier A); [manual]: MANUAL_SENSOR (fixed times per request); [motion]: mean
     * rotation rate of the device in rad/s; [stats]: statistics of the newest raw frame, null = none yet.
     * [appliedEv]: the viewfinder is already exposed this much lower (measurement converted back accordingly, otherwise the choice
     * escalates: exposed lower, the shadows look darker and the range larger); [current]: previous
     * method for the thresholds with spacing.
     */
    fun choose(setting: HdrSetting, ring: Boolean, manual: Boolean, raw: Boolean, stats: RawStats?, motion: Double,
               shaken: Boolean = motion > SHAKE_RAD_S, appliedEv: Double = 0.0, current: HdrMethod? = null,
               noise: Pair<Double, Double>? = null): HdrPlan {
        if (!raw || setting == HdrSetting.OFF) return HdrPlan(HdrMethod.SINGLE)
        val series = { k: Double -> HdrPlan(HdrMethod.SERIES, k, framesFor(k)) }
        return when (setting) {
            HdrSetting.SERIES -> if (ring) series(underEv(stats, appliedEv, noise)) else HdrPlan(HdrMethod.SINGLE)
            HdrSetting.SERIES_HIGHLIGHTS -> when {
                ring && manual -> HdrPlan(HdrMethod.SERIES_HIGHLIGHTS, frames = 6, evs = shortEvs(stats, appliedEv))
                ring -> series(underEv(stats, appliedEv, noise))
                else -> HdrPlan(HdrMethod.SINGLE)
            }
            HdrSetting.BRACKET -> when {
                manual -> HdrPlan(HdrMethod.BRACKET, evs = listOf(0.0, -2.0, 2.0))
                ring -> series(underEv(stats, appliedEv, noise))
                else -> HdrPlan(HdrMethod.SINGLE)
            }
            else -> auto(ring, manual, stats, motion, shaken, appliedEv, current, noise)
        }
    }

    private fun auto(ring: Boolean, manual: Boolean, stats: RawStats?, motion: Double, shaken: Boolean,
                     appliedEv: Double, current: HdrMethod?, noise: Pair<Double, Double>?): HdrPlan {
        if (!ring) return HdrPlan(HdrMethod.SINGLE)                                        // rule 1
        if (shaken) return HdrPlan(HdrMethod.SERIES, 0.0, framesFor(0.0))  // rule 2
        val s = stats ?: return HdrPlan(HdrMethod.SERIES, 0.0, framesFor(0.0))
        val k = underEv(s, appliedEv, noise)
        if (k <= 0.0) return HdrPlan(HdrMethod.SERIES, 0.0, framesFor(0.0))  // rule 3: nothing clipped
        val wide = current == HdrMethod.BRACKET || current == HdrMethod.SERIES_HIGHLIGHTS
        // If the own underexposure pushes the shadows below the measuring range (low at the floor), the back-converted
        // range is not a measured value. Then it stays with the series, otherwise the choice oscillates between series and bracket.
        val lowUnknown = appliedEv > 0.0 && s.low < RawStatsCalc.LOW_FLOOR
        val range = sceneRange(s, appliedEv)
        if (lowUnknown || range <= (if (wide) RANGE_OFF_EV else RANGE_ON_EV) || !manual)
            return HdrPlan(HdrMethod.SERIES, k, framesFor(k))  // rule 4
        val tripod = motion < (if (current == HdrMethod.BRACKET) TRIPOD_OFF_RAD_S else TRIPOD_RAD_S)
        return if (tripod) HdrPlan(HdrMethod.BRACKET, evs = listOf(0.0, -2.0, 2.0))      // rule 5
        else HdrPlan(HdrMethod.SERIES_HIGHLIGHTS, frames = 6, evs = shortEvs(s, appliedEv))
    }

    /** Range of the scene in EV: the darkest point converted back to the exposure without underexposure. */
    fun sceneRange(s: RawStats, appliedEv: Double = 0.0): Double =
        log2(max(s.high, 1e-6) / (max(s.low, 1e-6) * 2.0.pow(appliedEv)))

    /**
     * Shake with hysteresis (docs/16 §4.2): on from [SHAKE_RAD_S], off only below [SHAKE_OFF_RAD_S]. Otherwise the
     * choice jumps back and forth at the threshold when held by hand (selfie).
     */
    fun shaking(motion: Double, was: Boolean): Boolean = if (was) motion > SHAKE_OFF_RAD_S else motion > SHAKE_RAD_S

    /**
     * Underexposure with hysteresis (docs/16 §4.2): more immediately (protect highlights), less only from ⅔ EV difference.
     * Small fluctuations of the image thus change neither exposure nor display.
     */
    fun settle(target: Double, current: Double): Double =
        if (target > current || target <= current - SETTLE_DOWN_EV + 1e-9) target else current

    /**
     * Against oscillation of the underexposure (2026-11-24): On the Pixel the AE does not follow the compensation 1:1, and the decrease
     * estimated from the highlight headroom was often too large. Then the highlights clipped again, k rose, and
     * the viewfinder oscillated every few seconds between 0 and 3 EV. Therefore: after an increase no decrease for [STILL_HOLD_MS]
     * (even brief brightness jumps of the scene raise k; with 5 s the viewfinder still pumped every 10–20 s),
     * afterwards at most [MAX_DOWN_EV] per change. If the device moves ([moved]), the hold time is dropped, but
     * lowering still happens only in steps: Going straight to 0 made the viewfinder flicker when panning across a lamp
     * (0, then immediately 3 EV again, 2026-11-24).
     * [target]: desired, [current]: set underexposure; [sinceRaiseMs]: time since the last increase.
     */
    fun limitDown(target: Double, current: Double, sinceRaiseMs: Long, moved: Boolean): Double = when {
        target >= current -> target
        !moved && sinceRaiseMs < STILL_HOLD_MS -> current
        else -> max(target, current - MAX_DOWN_EV)
    }

    /**
     * Brightening of dark scenes via the camera's exposure compensation (docs/22 §6, 2026-11-24): The Pixel AE exposes
     * tightly at high contrast; if the viewfinder lifts the 8-bit image by several EV, it becomes blotchy with noise. Therefore the
     * camera exposes brighter by the need [need] (Viewfinder.liftNeedEv, relative to the camera without compensation), at most
     * [MAX_BRIGHT_EV] and at most so far that the 99.9 % quantile does not reach [CLIP_LEVEL] with [HEADROOM_RESERVE_EV] headroom.
     * [effective]: effective compensation (positive = brighter) at which [stats] were measured. Rounded down to ⅓ EV,
     * ≥ 0; without statistics 0 (the highlights are unknown).
     */
    fun brightEv(need: Double, stats: RawStats?, effective: Double): Double {
        val s = stats ?: return 0.0
        if (!need.isFinite() || !effective.isFinite()) return 0.0
        val b = minOf(need, brightRoomEv(s, effective), MAX_BRIGHT_EV)
        return max(floor(b * 3.0 + 1e-6) / 3.0, 0.0) + 0.0  // + 0.0: no −0.0
    }

    /** Headroom of the highlights in EV, relative to the camera without compensation (see [brightEv]). */
    fun brightRoomEv(s: RawStats, effective: Double): Double =
        log2(CLIP_LEVEL / max(s.headroomHigh, 1e-6)) - HEADROOM_RESERVE_EV + effective

    /**
     * Brightening with hysteresis: changes only from [SETTLE_DOWN_EV], so that the viewfinder does not pump on every measurement.
     * Less immediately if the highlights demand it ([room] below the set brightening [current]). After a
     * decrease ([sinceLowerMs]) no increase for [REBOUND_MS], otherwise it oscillates (on the Pixel 1 → 0 → 1 every second).
     */
    fun settleBright(target: Double, current: Double, room: Double, sinceLowerMs: Long = Long.MAX_VALUE): Double = when {
        target < current && room < current -> target
        target > current && sinceLowerMs < REBOUND_MS -> current
        abs(target - current) >= SETTLE_DOWN_EV - 1e-9 -> target
        else -> current
    }

    /**
     * M1: low enough that the highlights do not clip; the fraction falls by roughly half per EV (rough), in ⅓ EV.
     * [appliedEv]: underexposure already applied at which [stats] were measured; the need counts from there (an
     * image exposed lower has fewer clipped highlights without the scene being different). Below the threshold
     * it falls at most by the headroom that the 99.9 % quantile still leaves up to [CLIP_LEVEL], minus
     * [HEADROOM_RESERVE_EV] (the fraction alone does
     * not say how close the highlights are to clipping; otherwise the viewfinder oscillates between low and full), and at most
     * by 4 EV per measurement.
     */
    fun underEv(stats: RawStats?, appliedEv: Double = 0.0, noise: Pair<Double, Double>? = null): Double {
        val s = stats ?: return 0.0
        val share = max(s.clippedShare, CLIP_SHARE / 16.0)
        var step = log2(share / CLIP_SHARE)
        if (step < 0.0) step = max(step, -max(log2(CLIP_LEVEL / max(s.headroomHigh, 1e-6)) - HEADROOM_RESERVE_EV, 0.0))
        val k = (appliedEv + step).coerceIn(0.0, MAX_UNDER_EV)
        return min(ceil(k * 3.0 - 1e-6) / 3.0, noiseLimitEv(s, appliedEv, noise)) + 0.0  // + 0.0: no −0.0
    }

    /**
     * Noise limit of the underexposure (2026-11-18): largest k in ⅓ EV at which the series of [framesFor] (k) frames
     * reaches at the median at least the signal-to-noise ratio of a single image without underexposure:
     * √N · SNR(m₀ · 2^−k) ≥ [NOISE_TOLERANCE] · SNR(m₀), SNR(m) = m / √(S·m + O), m₀ = median converted back to the exposure without compensation.
     * With photon noise N ≥ 2^k suffices (free up to [MAX_UNDER_EV]), with read noise only
     * N ≥ 4^k (with 12 frames at most 1⅔ EV). Without median or noise profile no limit applies ([MAX_UNDER_EV]).
     */
    fun noiseLimitEv(stats: RawStats, appliedEv: Double = 0.0, noise: Pair<Double, Double>?): Double {
        val (s, o) = noise ?: return MAX_UNDER_EV
        val m0 = stats.median * 2.0.pow(appliedEv)
        if (!(m0 > 0.0) || !(s >= 0.0) || !(o >= 0.0)) return MAX_UNDER_EV
        val snr = { m: Double -> m / sqrt(max(s * m + o, 1e-30)) }
        val single = snr(m0)
        var best = 0.0
        for (i in 1..(MAX_UNDER_EV * 3.0).roundToInt()) {
            val k = i / 3.0
            if (sqrt(framesFor(k).toDouble()) * snr(m0 * 2.0.pow(-k)) >= NOISE_TOLERANCE * single) best = k else break
        }
        return best
    }

    /** N ≈ 4^k for equal shadows, limited (docs/16 §3.2); without underexposure the series of the ring buffer (6). */
    fun framesFor(k: Double): Int = if (k <= 0.0) 6 else min(MAX_FRAMES, max(4, 4.0.pow(k).roundToInt()))

    /**
     * Night weight 0 … 1: SNR = m / √(S·m + O) at the median m of the
     * raw frame with the noise profile (S, O) of the camera, smoothstep in log SNR between [SNR_DAY] (0) and
     * [SNR_NIGHT] (1). 0 if median or noise profile are missing.
     */
    fun nightWeight(stats: RawStats?, noise: Pair<Double, Double>?): Double {
        val m = stats?.median ?: return 0.0
        val (s, o) = noise ?: return 0.0
        if (!(m > 0.0) || !(s >= 0.0) || !(o >= 0.0)) return 0.0
        val snr = m / sqrt(max(s * m + o, 1e-30))
        val u = ((ln(SNR_DAY) - ln(max(snr, 1e-12))) / (ln(SNR_DAY) - ln(SNR_NIGHT))).coerceIn(0.0, 1.0)
        return u * u * (3.0 - 2.0 * u)
    }

    /** Trailing frames of the series at night: 0 … [NIGHT_TRAILING] with the night weight. */
    fun trailingFor(night: Double): Int = (night.coerceIn(0.0, 1.0) * NIGHT_TRAILING).roundToInt()

    /**
     * Trailing frames of the series with underexposure [k]: enough that together with the ring buffer
     * (`framesFor(0.0)` frames) they give at least `framesFor(k)`. [noiseLimitEv] calculates with this. Previously the series
     * by day recorded only the ring buffer, and the shadows were noisier at k = 3 than a single image
     * (audit 2026-11-24).
     */
    fun trailingFor(night: Double, k: Double): Int =
        max(trailingFor(night), framesFor(k) - framesFor(0.0)).coerceIn(0, NIGHT_TRAILING)

    /**
     * "HDR off" at night: series without underexposure, only for averaging against noise. A single image is too
     * noisy at night, and stronger denoising smears details. Applies from night weight [NIGHT_SERIES_MIN], only with
     * raw and ring buffer; otherwise null, then it stays with the single image. If it is already running ([was]), it ends only below
     * [NIGHT_SERIES_OFF] (2026-11-24: around 0.1 the display switched every second when panning).
     */
    fun nightSeries(setting: HdrSetting, ring: Boolean, raw: Boolean, night: Double, was: Boolean = false): HdrPlan? =
        if (setting == HdrSetting.OFF && ring && raw && night >= (if (was) NIGHT_SERIES_OFF else NIGHT_SERIES_MIN))
            HdrPlan(HdrMethod.SERIES, 0.0, framesFor(0.0), trailing = trailingFor(night))
        else null

    /** M3: short frames, depending on the extent of the highlights −2 … −4 EV (one to two frames). */
    fun shortEvs(stats: RawStats?, appliedEv: Double = 0.0): List<Double> {
        val k = underEv(stats, appliedEv)
        return if (k <= 1.0) listOf(-2.0) else listOf(-2.0, -4.0)
    }
}
