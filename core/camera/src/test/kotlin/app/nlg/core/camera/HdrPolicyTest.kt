package app.nlg.core.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

/** Automatic choice of the HDR method (docs/16 §4, §7). */
class HdrPolicyTest {
    private val bright = RawStats(clippedShare = 0.02, low = 1e-4, high = 1.0)   // window, large range
    private val soft = RawStats(clippedShare = 0.0001, low = 0.01, high = 0.8)    // nothing clipped

    @Test
    fun withoutRawOrSwitchedOffItIsASingleFrame() {
        assertEquals(HdrMethod.SINGLE, HdrPolicy.choose(HdrSetting.AUTO, ring = true, manual = true, raw = false, stats = bright, motion = 0.0).method)
        assertEquals(HdrMethod.SINGLE, HdrPolicy.choose(HdrSetting.OFF, ring = true, manual = true, raw = true, stats = bright, motion = 0.0).method)
        assertEquals(HdrMethod.SINGLE, HdrPolicy.choose(HdrSetting.AUTO, ring = false, manual = true, raw = true, stats = bright, motion = 0.0).method)
    }

    @Test
    fun autoFollowsTheRules() {
        // nothing clipped → series without underexposure
        val calm = HdrPolicy.choose(HdrSetting.AUTO, ring = true, manual = true, raw = true, stats = soft, motion = 0.1)
        assertEquals(HdrPlan(HdrMethod.SERIES, 0.0, 6), calm)
        // motion → series, short times
        assertEquals(0.0, HdrPolicy.choose(HdrSetting.AUTO, true, true, true, bright, motion = 1.0).underEv, 0.0)
        // large range, steady hand → series + highlights; tripod → exposure bracket
        assertEquals(HdrMethod.SERIES_HIGHLIGHTS, HdrPolicy.choose(HdrSetting.AUTO, true, true, true, bright, 0.1).method)
        assertEquals(HdrMethod.BRACKET, HdrPolicy.choose(HdrSetting.AUTO, true, true, true, bright, 0.01).method)
        // without manual exposure (emulator): series, exposed lower
        val m1 = HdrPolicy.choose(HdrSetting.AUTO, true, manual = false, raw = true, stats = bright, motion = 0.1)
        assertEquals(HdrMethod.SERIES, m1.method)
        assertEquals(3.0, m1.underEv, 1e-9)  // log2(20) ≈ 4.3 → limited to 3
        assertEquals(12, m1.frames)
    }

    @Test
    fun underexposureAndFrameCount() {
        assertEquals(0.0, HdrPolicy.underEv(soft), 0.0)
        assertEquals(1.0, HdrPolicy.underEv(RawStats(0.002, 0.01, 1.0)), 1e-9)
        assertEquals(4.0 / 3.0, HdrPolicy.underEv(RawStats(0.0025, 0.01, 1.0)), 1e-9)  // log2(2.5) = 1.32 → ⅓ step above
        assertEquals(6, HdrPolicy.framesFor(0.0))
        assertEquals(4, HdrPolicy.framesFor(1.0))
        assertEquals(12, HdrPolicy.framesFor(2.0))
        assertEquals(listOf(-2.0, -4.0), HdrPolicy.shortEvs(bright))
    }

    @Test
    fun explicitSettingsFallBackWhenTheCameraCannot() {
        assertEquals(HdrMethod.SERIES, HdrPolicy.choose(HdrSetting.BRACKET, ring = true, manual = false, raw = true, stats = bright, motion = 0.0).method)
        assertEquals(HdrMethod.BRACKET, HdrPolicy.choose(HdrSetting.BRACKET, ring = false, manual = true, raw = true, stats = null, motion = 0.0).method)
        assertEquals(HdrMethod.SINGLE, HdrPolicy.choose(HdrSetting.SERIES, ring = false, manual = true, raw = true, stats = null, motion = 0.0).method)
    }

    @Test
    fun hysteresisKeepsTheChoiceSteady() {
        // Shake: on from 0.35, off only below 0.25 rad/s
        assertEquals(false, HdrPolicy.shaking(0.30, was = false))
        assertEquals(true, HdrPolicy.shaking(0.40, was = false))
        assertEquals(true, HdrPolicy.shaking(0.30, was = true))
        assertEquals(false, HdrPolicy.shaking(0.20, was = true))
        // Underexposure: more immediately, less only from ⅔ EV
        assertEquals(4.0 / 3.0, HdrPolicy.settle(4.0 / 3.0, 1.0), 1e-9)
        assertEquals(1.0, HdrPolicy.settle(2.0 / 3.0, 1.0), 1e-9)
        assertEquals(1.0 / 3.0, HdrPolicy.settle(1.0 / 3.0, 1.0), 1e-9)
        assertEquals(0.0, HdrPolicy.settle(0.0, 2.0 / 3.0), 1e-9)
        assertEquals(1.0 / 3.0, HdrPolicy.settle(0.0, 1.0 / 3.0), 1e-9)
        assertEquals(0.0, HdrPolicy.settle(0.0, 1.0), 1e-9)
        // shaken → no underexposure, even if the threshold has just been undercut
        assertEquals(0.0, HdrPolicy.choose(HdrSetting.AUTO, true, false, true, bright, motion = 0.3, shaken = true).underEv, 0.0)
    }

    /** Measured on the Pixel (2026-11-08): without back-conversion the choice jumped every second between series −3 EV and bracket. */
    @Test
    fun underexposureDoesNotFeedBackIntoTheChoice() {
        val atZero = RawStats(clippedShare = 0.0097, low = 4.7e-4, high = 0.9576)    // compensation 0
        val atMinus3 = RawStats(clippedShare = 0.0116, low = 1.6e-5, high = 0.9576)  // compensation −3 EV
        val a = HdrPolicy.choose(HdrSetting.AUTO, true, true, true, atZero, motion = 0.01)
        assertEquals(HdrPlan(HdrMethod.SERIES, 3.0, 12), a)
        // exposed lower: shadows look darker, converted back it stays the series
        val b = HdrPolicy.choose(HdrSetting.AUTO, true, true, true, atMinus3, motion = 0.01, appliedEv = 3.0, current = a.method)
        assertEquals(a, b)
    }

    @Test
    fun underEvCountsFromTheAppliedCorrection() {
        assertEquals(1.0, HdrPolicy.underEv(RawStats(0.0005, 0.01, 0.3), appliedEv = 2.0), 1e-9)  // 2 + log2(0.5)
        assertEquals(3.0, HdrPolicy.underEv(RawStats(0.0009, 0.01, 1.0), appliedEv = 3.0), 1e-9)   // almost free: stays
        // Below the threshold the underexposure falls at most by the headroom until clipping (99.9 % quantile)
        assertEquals(3.0, HdrPolicy.underEv(RawStats(0.0, 0.01, 1.0), appliedEv = 3.0), 1e-9)      // highlights at the edge
        assertEquals(4.0 / 3.0, HdrPolicy.underEv(RawStats(0.0, 0.01, 0.225), appliedEv = 3.0), 1e-9)  // 2 EV headroom − ⅓
        assertEquals(0.0, HdrPolicy.underEv(RawStats(0.0, 0.01, 0.05), appliedEv = 3.0), 1e-9)     // dark scene
        assertEquals(HdrPlan(HdrMethod.SERIES, 0.0, 6), HdrPolicy.choose(HdrSetting.AUTO, true, true, true, RawStats(0.0, 0.01, 1.0), 0.1))  // not −0.0
    }

    /**
     * Measured on the Pixel (2026-11-18, hall in red stage light, front camera ISO 58): The red screens made −3 EV
     * get chosen, the median was then at 3e-4 of the white level. 12 frames do not compensate 3 EV with read noise, the
     * photo was noisier than a single image. The noise limit allows only −2 EV there.
     */
    @Test
    fun noiseLimitsTheUnderexposure() {
        val hall = RawStats(clippedShare = 0.02, low = 1e-5, high = 1.0, median = 3e-4)
        val noise = 1.1e-5 to 4e-8
        assertEquals(2.0, HdrPolicy.noiseLimitEv(hall, appliedEv = 3.0, noise = noise), 1e-9)
        assertEquals(2.0, HdrPolicy.underEv(hall, appliedEv = 3.0, noise = noise), 1e-9)
        assertEquals(HdrPlan(HdrMethod.SERIES, 2.0, 12),
            HdrPolicy.choose(HdrSetting.AUTO, true, false, true, hall, 0.1, appliedEv = 3.0, noise = noise))
        // read noise only: N ≥ 4^k needed, with 12 frames at most 1⅔ EV
        assertEquals(5.0 / 3.0, HdrPolicy.noiseLimitEv(RawStats(0.02, 1e-5, 1.0, median = 1e-3), noise = 0.0 to 1e-8), 1e-9)
        // Day (median 10 %, photon noise): full 3 EV
        assertEquals(3.0, HdrPolicy.noiseLimitEv(RawStats(0.02, 1e-4, 1.0, median = 0.1), noise = 3e-4 to 1.9e-7), 1e-9)
        // without median or noise profile: no limit
        assertEquals(3.0, HdrPolicy.noiseLimitEv(RawStats(0.02, 1e-5, 1.0), noise = noise), 0.0)
        assertEquals(3.0, HdrPolicy.noiseLimitEv(hall, appliedEv = 3.0, noise = null), 0.0)
    }

    @Test
    fun underexposureDoesNotSwingBackOnAStillScene() {
        // Measured on the Pixel (2026-11-14, window in the image, device lies still): at −3 EV nothing clipped anymore,
        // brightest points at 57 %; back at 0 EV 5 % clipped again. Before, this oscillated every ≈ 5 s.
        val at3 = RawStats(0.0, 1.6e-5, 0.5694, 6.4e-5)
        assertEquals(3.0, HdrPolicy.settle(HdrPolicy.underEv(at3, appliedEv = 3.0), 3.0), 1e-9)
        val dimmer = RawStats(0.0, 1.6e-5, 0.5221, 6.4e-5)  // 52 %: just over ⅔ EV headroom, without reserve it oscillated
        assertEquals(3.0, HdrPolicy.settle(HdrPolicy.underEv(dimmer, appliedEv = 3.0), 3.0), 1e-9)
    }

    @Test
    fun lowAtTheHistogramFloorDoesNotSwitchToBracket() {
        // Emulator values of 2026-11-21 (front camera): series with −1.67 EV pushes low to the floor, the range jumps
        // above 13 EV, the bracket sets the compensation to 0, and the series starts over. That must not happen.
        val atZero = RawStats(clippedShare = 0.58, low = 5e-4, high = 0.957, median = 0.677)
        val first = HdrPolicy.choose(HdrSetting.AUTO, true, true, true, atZero, 0.0, current = HdrMethod.SERIES)
        assertEquals(HdrMethod.SERIES, first.method)
        assertTrue(first.underEv > 0.0)
        val under = RawStats(clippedShare = 0.0, low = 1.6e-5, high = 0.52, median = 0.2)
        assertTrue(under.low < RawStatsCalc.LOW_FLOOR)
        assertTrue(HdrPolicy.sceneRange(under, 5.0 / 3.0) > HdrPolicy.RANGE_ON_EV)
        val next = HdrPolicy.choose(HdrSetting.AUTO, true, true, true, under, 0.0, appliedEv = 5.0 / 3.0, current = HdrMethod.SERIES)
        assertEquals(HdrMethod.SERIES, next.method)
        assertTrue(next.underEv > 0.0)
        // Without underexposure or with low above the floor the choice stays as before: bracket again.
        assertEquals(HdrMethod.BRACKET, HdrPolicy.choose(HdrSetting.AUTO, true, true, true,
            RawStats(0.02, 1.6e-5, 1.0), 0.0, current = HdrMethod.SERIES).method)
        assertEquals(HdrMethod.BRACKET, HdrPolicy.choose(HdrSetting.AUTO, true, true, true,
            RawStats(0.0, 2e-5, 0.6), 0.0, appliedEv = 5.0 / 3.0, current = HdrMethod.SERIES).method)
    }

    @Test
    fun floorMatchesTheLowestHistogramBin() {
        val black = ShortArray(64) { 64 }
        val stats = RawStatsCalc.compute(List(8) { black to black }, 64, blackLevel = 64, whiteLevel = 1023)
        assertTrue(stats.low < RawStatsCalc.LOW_FLOOR)
        assertTrue(2.0.pow(1.5 / 8.0 - RawStatsCalc.STOPS) > RawStatsCalc.LOW_FLOOR)
    }

    @Test
    fun methodSwitchesWithAGap() {
        val mid = RawStats(clippedShare = 0.02, low = 2e-4, high = 1.0)  // 12.3 EV: between the thresholds
        assertEquals(HdrMethod.SERIES, HdrPolicy.choose(HdrSetting.AUTO, true, true, true, mid, 0.1, current = HdrMethod.SERIES).method)
        assertEquals(HdrMethod.SERIES_HIGHLIGHTS,
            HdrPolicy.choose(HdrSetting.AUTO, true, true, true, mid, 0.1, current = HdrMethod.SERIES_HIGHLIGHTS).method)
        // Tripod: on below 0.02 rad/s, off only above 0.04
        assertEquals(HdrMethod.BRACKET, HdrPolicy.choose(HdrSetting.AUTO, true, true, true, bright, 0.03, current = HdrMethod.BRACKET).method)
        assertEquals(HdrMethod.SERIES_HIGHLIGHTS,
            HdrPolicy.choose(HdrSetting.AUTO, true, true, true, bright, 0.03, current = HdrMethod.SERIES_HIGHLIGHTS).method)
    }

    @Test
    fun nightWeightFromMedianAndNoiseProfile() {
        val noise = 3e-4 to 1.9e-7  // Pixel at ISO 376 (night reference)
        // Day: median 10 % of the white level, SNR ≈ 18 → no night
        assertEquals(0.0, HdrPolicy.nightWeight(RawStats(0.0, 0.01, 0.9, median = 0.1), noise), 1e-12)
        // deep night: SNR ≈ 1 → full night
        assertEquals(1.0, HdrPolicy.nightWeight(RawStats(0.0, 1e-5, 0.5, median = 3e-4), noise), 1e-12)
        // in between: SNR = 4 lies exactly in the middle in log SNR between 8 and 2
        val m = 4.0 * 4.0 * 3e-4 / 2.0 + kotlin.math.sqrt((4.0 * 4.0 * 3e-4).let { it * it } / 4.0 + 16.0 * 1.9e-7)
        assertEquals(0.5, HdrPolicy.nightWeight(RawStats(0.0, 1e-4, 0.5, median = m), noise), 1e-9)
        // without median or noise profile: no night
        assertEquals(0.0, HdrPolicy.nightWeight(RawStats(0.0, 1e-5, 0.5), noise), 0.0)
        assertEquals(0.0, HdrPolicy.nightWeight(RawStats(0.0, 1e-5, 0.5, median = 3e-4), null), 0.0)
        assertEquals(0, HdrPolicy.trailingFor(0.0))
        assertEquals(3, HdrPolicy.trailingFor(0.5))
        assertEquals(6, HdrPolicy.trailingFor(1.0))
    }

    @Test
    fun switchedOffTakesASeriesAtNight() {
        val night = HdrPolicy.nightSeries(HdrSetting.OFF, ring = true, raw = true, night = 1.0)!!
        assertEquals(HdrMethod.SERIES, night.method)
        assertEquals(0.0, night.underEv, 0.0)                       // no underexposure
        assertEquals(HdrPolicy.framesFor(0.0) + HdrPolicy.NIGHT_TRAILING, night.frames + night.trailing)
        // Day: below the threshold it stays with the single image
        assertEquals(null, HdrPolicy.nightSeries(HdrSetting.OFF, ring = true, raw = true, night = 0.05))
        // Hysteresis: a running night series ends only below NIGHT_SERIES_OFF
        assertEquals(null, HdrPolicy.nightSeries(HdrSetting.OFF, ring = true, raw = true, night = 0.08))
        assertEquals(HdrMethod.SERIES,
            HdrPolicy.nightSeries(HdrSetting.OFF, ring = true, raw = true, night = 0.08, was = true)?.method)
        assertEquals(null, HdrPolicy.nightSeries(HdrSetting.OFF, ring = true, raw = true, night = 0.04, was = true))
        // without ring buffer no series
        assertEquals(null, HdrPolicy.nightSeries(HdrSetting.OFF, ring = false, raw = true, night = 1.0))
        // only for "off"; auto decides by itself
        assertEquals(null, HdrPolicy.nightSeries(HdrSetting.AUTO, ring = true, raw = true, night = 1.0))
    }

    /**
     * Control loop as in the viewfinder (2026-11-21): Without compensation 0.4 % clip, about half as many per EV lower. With
     * the statistics at the actual exposure (RawStatsCalc) the underexposure stops at 2 EV. Before,
     * statsOf already backed out the compensation and underEv counted it once more: The need grew by
     * 2 EV per step, up to −3 EV.
     */
    @Test
    fun underexposureSettlesWithStatsAtTheRealExposure() {
        fun atReal(k: Double) = RawStats(clippedShare = 0.004 * 2.0.pow(-k), low = 1e-3 * 2.0.pow(-k), high = 0.95)
        var k = 0.0
        repeat(10) { k = HdrPolicy.settle(HdrPolicy.underEv(atReal(k), appliedEv = k), k) }
        assertEquals(2.0, k, 1e-9)
        // counted twice (statistics without compensation): runs up to the maximum
        var double = 0.0
        repeat(10) { double = HdrPolicy.settle(HdrPolicy.underEv(atReal(0.0), appliedEv = double), double) }
        assertEquals(HdrPolicy.MAX_UNDER_EV, double, 1e-9)
    }

    @Test
    fun brighteningFollowsTheNeedUpToTheHighlightsAndTheLimit() {
        // Highlights at 0.9/16 of the white level: 4 EV headroom, minus ⅓ EV reserve
        val dark = RawStats(0.0, 0.001, 0.9 / 16.0)
        assertEquals(1.0, HdrPolicy.brightEv(1.2, dark, 0.0), 1e-9)          // rounded down to ⅓ EV
        assertEquals(HdrPolicy.MAX_BRIGHT_EV, HdrPolicy.brightEv(4.0, dark, 0.0), 1e-9)
        // Highlights only 1 EV below the limit: at most ⅔ EV
        val near = RawStats(0.0, 0.001, 0.9 / 2.0)
        assertEquals(2.0 / 3.0, HdrPolicy.brightEv(3.0, near, 0.0), 1e-9)
        // measured with +⅔ EV: the headroom counts without compensation, the brightening stays
        assertEquals(2.0 / 3.0, HdrPolicy.brightEv(3.0, RawStats(0.0, 0.001, 0.9 / 2.0.pow(1.0 / 3.0)), 2.0 / 3.0), 1e-9)
        // bright scene, clipped highlights or no statistics: no brightening
        assertEquals(0.0, HdrPolicy.brightEv(-1.0, dark, 0.0), 0.0)
        assertEquals(0.0, HdrPolicy.brightEv(3.0, RawStats(0.01, 0.001, 1.0), 0.0), 0.0)
        assertEquals(0.0, HdrPolicy.brightEv(3.0, null, 0.0), 0.0)
        // colored light: the brightest channel counts, not the mean
        assertEquals(0.0, HdrPolicy.brightEv(3.0, RawStats(0.0, 0.001, 0.9 / 16.0, peak = 0.85), 0.0), 0.0)
    }

    @Test
    fun underexposureKeepsTheBrightestChannelBelowClipping() {
        // measured at 3 EV lower: mean far down, red of a warm lamp only 1 EV below the limit
        val lamp = RawStats(0.0, 0.001, 0.08, peak = 0.45)
        assertEquals(7.0 / 3.0, HdrPolicy.underEv(lamp, 3.0), 1e-9)
        assertEquals(0.0, HdrPolicy.underEv(RawStats(0.0, 0.001, 0.08), 3.0), 1e-9)  // without peak as before
    }

    @Test
    fun brighteningChangesOnlyInLargerStepsUnlessTheHighlightsNeedLess() {
        assertEquals(1.0, HdrPolicy.settleBright(4.0 / 3.0, 1.0, 3.0), 1e-9)   // ⅓ EV more: stays
        assertEquals(1.0, HdrPolicy.settleBright(2.0 / 3.0, 1.0, 3.0), 1e-9)   // ⅓ EV less: stays
        assertEquals(5.0 / 3.0, HdrPolicy.settleBright(5.0 / 3.0, 1.0, 3.0), 1e-9)
        assertEquals(0.0, HdrPolicy.settleBright(0.0, 1.0, 3.0), 1e-9)
        assertEquals(2.0 / 3.0, HdrPolicy.settleBright(2.0 / 3.0, 1.0, 0.8), 1e-9)  // highlights: less immediately
        // shortly after a decrease not more again, afterwards yes
        assertEquals(0.0, HdrPolicy.settleBright(1.0, 0.0, 3.0, sinceLowerMs = 1_000L), 1e-9)
        assertEquals(1.0, HdrPolicy.settleBright(1.0, 0.0, 3.0, sinceLowerMs = HdrPolicy.REBOUND_MS), 1e-9)
    }

    @Test
    fun underexposureDoesNotDropRightAfterARaiseAndOnlyInSteps() {
        // more: immediately
        assertEquals(3.0, HdrPolicy.limitDown(3.0, 1.0, sinceRaiseMs = 0, moved = false), 1e-9)
        // shortly after an increase: stays
        assertEquals(3.0, HdrPolicy.limitDown(1.0 / 3.0, 3.0, sinceRaiseMs = 2_000, moved = false), 1e-9)
        assertEquals(3.0, HdrPolicy.limitDown(1.0 / 3.0, 3.0, sinceRaiseMs = HdrPolicy.STILL_HOLD_MS - 1, moved = false), 1e-9)
        // later: at most MAX_DOWN_EV per change
        assertEquals(2.0, HdrPolicy.limitDown(1.0 / 3.0, 3.0, sinceRaiseMs = HdrPolicy.STILL_HOLD_MS, moved = false), 1e-9)
        assertEquals(2.5, HdrPolicy.limitDown(2.5, 3.0, sinceRaiseMs = HdrPolicy.STILL_HOLD_MS, moved = false), 1e-9)
        // Device moves: no hold time, but lowering only in steps; more still immediately
        assertEquals(2.0, HdrPolicy.limitDown(0.0, 3.0, sinceRaiseMs = 0, moved = true), 1e-9)  // without hold time, in steps
        assertEquals(3.0, HdrPolicy.limitDown(3.0, 2.0, sinceRaiseMs = 0, moved = true), 1e-9)
    }

    @Test
    fun underexposedSeriesTakesAsManyFramesAsTheNoiseLimitAssumes() {
        // Ring buffer 6 frames; k = 3 calculates with 12, so 6 trailing, also by day
        assertEquals(HdrPolicy.framesFor(3.0) - HdrPolicy.framesFor(0.0), HdrPolicy.trailingFor(0.0, 3.0))
        assertEquals(0, HdrPolicy.trailingFor(0.0, 0.0))
        assertEquals(0, HdrPolicy.trailingFor(0.0, 1.0))  // 4 frames: the ring buffer suffices
        assertEquals(HdrPolicy.NIGHT_TRAILING, HdrPolicy.trailingFor(1.0, 1.0))  // night: more stays more
    }
}
