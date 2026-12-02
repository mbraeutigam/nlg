package app.nlg.feature.viewfinder

import app.nlg.core.camera.HdrMethod
import app.nlg.core.camera.HdrPolicy
import app.nlg.core.camera.RawStats
import app.nlg.core.settings.HdrMode
import org.junit.Assert.assertEquals
import org.junit.Test

/** Flow of the HDR planning in the viewfinder ([HdrPlanner]) with a camera dummy without Camera2. */
class HdrPlannerTest {
    private class FakeCamera : HdrCamera {
        override var ringPaused = false
        override var zslActive = true
        override var canBracket = false
        override var canCaptureRaw = true
        override var rawStats: RawStats? = null
        override var noiseProfile: Pair<Double, Double>? = null
        override var hdrStatsFresh = true
        override var exposureCompensationEv = 0.0
        // The AE follows the correction 1:1
        override val appliedCompensationEv get() = exposureCompensationEv
        override fun setExposureCompensation(ev: Double) { exposureCompensationEv = ev }
    }

    private val meter = object : HdrMeter {
        override val liftNeedEv = 0.0
        override val meter: Double? = null
    }
    private val cam = FakeCamera()
    private var evChanges = 0
    private val planner = HdrPlanner(meter, onEvChanged = { evChanges++ }, debugLog = { false })

    private fun night(now: Long, weight: Double) = planner.update(now, cam, HdrMode.OFF, 0.0, weight)

    @Test
    fun nightSeriesStartsAboveThreshold() {
        night(0, 0.5)
        assertEquals(HdrMethod.SERIES, planner.plan.method)
        assertEquals(HdrPolicy.trailingFor(0.5), planner.plan.trailing)
    }

    @Test
    fun nightSeriesEndsOnlyAfterSwitchTime() {
        night(0, 0.5)
        night(500, 0.0)  // night weight falls: series stays, trailing frames adapt
        assertEquals(HdrMethod.SERIES, planner.plan.method)
        assertEquals(0, planner.plan.trailing)
        night(500 + HdrPolicy.SWITCH_MS - 1, 0.0)
        assertEquals(HdrMethod.SERIES, planner.plan.method)
        night(500 + HdrPolicy.SWITCH_MS, 0.0)
        assertEquals(HdrMethod.SINGLE, planner.plan.method)
    }

    @Test
    fun shortDipRestartsSwitchTime() {
        night(0, 0.5)
        night(500, 0.0)
        night(1_000, 0.5)  // back: wait time restarts at the next drop
        night(1_500, 0.0)
        night(1_500 + HdrPolicy.SWITCH_MS - 1, 0.0)
        assertEquals(HdrMethod.SERIES, planner.plan.method)
        night(1_500 + HdrPolicy.SWITCH_MS, 0.0)
        assertEquals(HdrMethod.SINGLE, planner.plan.method)
    }

    @Test
    fun nightThresholdHasHysteresis() {
        val between = (HdrPolicy.NIGHT_SERIES_OFF + HdrPolicy.NIGHT_SERIES_MIN) / 2
        night(0, between)  // from the single image: too little to start
        assertEquals(HdrMethod.SINGLE, planner.plan.method)
        night(500, 0.5)
        night(1_000, between)  // running series: enough to stay
        night(10_000, between)
        assertEquals(HdrMethod.SERIES, planner.plan.method)
    }

    @Test
    fun nothingChangesWhileCapturing() {
        night(0, 0.5)
        cam.ringPaused = true
        night(5_000, 0.0)
        night(10_000, 0.0)
        assertEquals(HdrMethod.SERIES, planner.plan.method)
    }

    private fun series(now: Long, stats: RawStats) {
        cam.rawStats = stats
        planner.update(now, cam, HdrMode.SERIES, 0.0, null)
    }

    @Test
    fun underExposureRisesAtOnceAndFallsWithHysteresis() {
        // 0.4 % blown out: 2 EV tighter, immediately
        series(10_000, RawStats(clippedShare = 0.004, low = 0.01, high = 0.5))
        assertEquals(2.0, planner.evApplied, 1e-9)
        assertEquals(-2.0, cam.exposureCompensationEv, 1e-9)
        assertEquals(1, evChanges)
        // Slightly less desired (1⅔ EV): below the hysteresis threshold, stays even long afterwards
        series(50_000, RawStats(clippedShare = 0.0005, low = 0.01, high = 0.5))
        series(60_000, RawStats(clippedShare = 0.0005, low = 0.01, high = 0.5))
        assertEquals(2.0, planner.evApplied, 1e-9)
        // Plenty of room (0 EV desired): only after SWITCH_MS and at most 1 EV per change
        val calm = RawStats(clippedShare = 0.0, low = 0.01, high = 0.1)
        series(70_000, calm)
        series(70_000 + HdrPolicy.SWITCH_MS - 1, calm)
        assertEquals(2.0, planner.evApplied, 1e-9)
        series(70_000 + HdrPolicy.SWITCH_MS, calm)
        assertEquals(1.0, planner.evApplied, 1e-9)
        assertEquals(1.0, planner.plan.underEv, 1e-9)
        assertEquals(2, evChanges)
    }

    @Test
    fun underExposureWaitsForFreshStats() {
        cam.hdrStatsFresh = false
        series(10_000, RawStats(clippedShare = 0.004, low = 0.01, high = 0.5))
        assertEquals(0.0, planner.evApplied, 1e-9)
        cam.hdrStatsFresh = true
        series(10_500, RawStats(clippedShare = 0.004, low = 0.01, high = 0.5))
        assertEquals(2.0, planner.evApplied, 1e-9)
    }
}
