package app.nlg.feature.viewfinder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QualityGovernorTest {
    private fun run(g: QualityGovernor, fromMs: Long, toMs: Long, lateShare: Double, headroom: Float? = null,
                    thermal: QualityGovernor.Thermal = QualityGovernor.Thermal.NONE,
                    busy: Boolean = false, hq: Boolean = true): List<QualityTier> {
        val changes = mutableListOf<QualityTier>()
        var t = fromMs
        while (t <= toMs) {
            g.update(t, lateShare, headroom, thermal, busy, hq)?.let { changes += it }
            t += 100
        }
        return changes
    }

    // HQ preview off (docs/09 §4.1): L1 saves nothing anymore (the adjacency effects are already missing); the regulation skips
    // L1 in both directions
    @Test
    fun withoutHqTheGovernorSkipsL1BothWays() {
        val g = QualityGovernor()
        assertEquals(listOf(QualityTier.L2, QualityTier.L3), run(g, 0, 5_000, 0.5, hq = false))
        assertEquals(listOf(QualityTier.L2, QualityTier.L0), run(g, 5_100, 40_000, 0.0, hq = false))
        assertEquals(QualityTier.L0, g.tier)
    }

    @Test
    fun stepsFollowTheEffects() {
        assertEquals(QualityTier.L1, QualityGovernor.stepDown(QualityTier.L0, hq = true))
        assertEquals(QualityTier.L2, QualityGovernor.stepDown(QualityTier.L0, hq = false))
        assertEquals(QualityTier.L2, QualityGovernor.stepDown(QualityTier.L1, hq = false))
        assertNull(QualityGovernor.stepDown(QualityTier.L3, hq = false))
        assertEquals(QualityTier.L1, QualityGovernor.stepUp(QualityTier.L2, hq = true))
        assertEquals(QualityTier.L0, QualityGovernor.stepUp(QualityTier.L2, hq = false))
        assertEquals(QualityTier.L2, QualityGovernor.stepUp(QualityTier.L3, hq = false))
        assertNull(QualityGovernor.stepUp(QualityTier.L1, hq = false))  // L1 acts like L0: no empty switch
        assertNull(QualityGovernor.stepUp(QualityTier.L0, hq = true))
    }

    @Test
    fun staysAtFullQualityWithoutLateFrames() {
        val g = QualityGovernor()
        assertEquals(emptyList<QualityTier>(), run(g, 0, 60_000, 0.0))
        assertEquals(QualityTier.L0, g.tier)
    }

    /**
     * Pixel, 2026-11-21: at 30 fps every frame took 31–34 ms, the old rule ("over 30 ms") counted almost all as
     * slow and downgraded to L3 within 5 s. Now only frames are counted whose distance is over 1.5 camera intervals;
     * in normal operation that is few.
     */
    @Test
    fun normalThirtyFpsDoesNotStepDown() {
        val g = QualityGovernor()
        assertEquals(emptyList<QualityTier>(), run(g, 0, 20_000, 0.02))
    }

    @Test
    fun stepsDownOneTierPerOneAndAHalfSecondsWhenLate() {
        val g = QualityGovernor()
        assertEquals(listOf(QualityTier.L1, QualityTier.L2, QualityTier.L3), run(g, 0, 5_000, 0.5))
    }

    @Test
    fun shortSpikesDoNotStepDown() {
        val g = QualityGovernor()
        for (k in 0 until 100) {  // 1 s late, 1 s calm, alternating
            val late = (k / 10) % 2 == 0
            assertNull(g.update(k * 100L, if (late) 0.5 else 0.0))
        }
    }

    @Test
    fun stepsUpOnlyAfterTenQuietSeconds() {
        val g = QualityGovernor()
        run(g, 0, 2_000, 0.5)
        assertEquals(QualityTier.L1, g.tier)
        assertEquals(emptyList<QualityTier>(), run(g, 2_100, 11_000, 0.0))
        assertEquals(listOf(QualityTier.L0), run(g, 11_100, 13_000, 0.0))
    }

    @Test
    fun severeHeatJumpsToLowestTier() {
        val g = QualityGovernor()
        assertEquals(QualityTier.L3, g.update(0, 0.0, thermal = QualityGovernor.Thermal.SEVERE))
    }

    @Test
    fun lowHeadroomCountsAsOverload() {
        val g = QualityGovernor()
        assertEquals(listOf(QualityTier.L1), run(g, 0, 1_600, 0.0, headroom = 0.97f))
    }

    @Test
    fun idleRateDropsToFifteen() {
        val r = IdleRate()
        r.activity(0)
        assertEquals(30, r.fps(9_000))
        assertEquals(15, r.fps(10_000))
        r.activity(12_000)
        assertEquals(30, r.fps(12_500))
    }

    /** Pixel, 2026-11-21: after every release 5–6 frames with 140–270 ms during development. */
    @Test
    fun noChangeWhileDevelopingAndShortlyAfter() {
        val g = QualityGovernor()
        assertEquals(emptyList<QualityTier>(), run(g, 0, 4_000, 0.8, busy = true))
        // afterwards HOLD_AFTER_BUSY_MS more without a change, even if the measurement stays bad
        assertEquals(emptyList<QualityTier>(), run(g, 4_100, 4_000 + QualityGovernor.HOLD_AFTER_BUSY_MS, 0.8))
        // then again the normal deadline of 1.5 s
        assertEquals(listOf(QualityTier.L1), run(g, 7_100, 8_700, 0.8))
    }

    @Test
    fun noStepUpWhileDeveloping() {
        val g = QualityGovernor()
        run(g, 0, 2_000, 0.5)
        assertEquals(QualityTier.L1, g.tier)
        // calm, but a development every few seconds: the 10 s start anew afterwards
        var t = 2_100L
        while (t <= 30_000) {
            assertNull(g.update(t, 0.0, busy = t % 5_000 == 0L))
            t += 100
        }
        assertEquals(QualityTier.L1, g.tier)
    }

    /**
     * Pixel, 2026-11-21 with the first version: on L1 the viewfinder needed 40 ms per frame at a 33.3 ms camera interval
     * (27.6 fps); no single frame was over 1.5 intervals, the tier stayed. The engine now counts every frame as
     * late as long as the viewfinder does not hold the beat on average (PaceMeter, test_frame_diag.cpp). On L2 it holds
     * it; the upgrade to L1 fails again, afterwards the controller waits twice as long.
     */
    @Test
    fun fortyMsFramesAtThirtyFpsStepDownWithoutPendulum() {
        val g = QualityGovernor()
        // L0 → L1 → L2 as long as the viewfinder is too slow (share 100 %)
        var tier = QualityTier.L0
        fun lateAt(t: QualityTier) = if (t.ordinal < QualityTier.L2.ordinal) 1.0 else 0.0
        val changes = mutableListOf<Pair<Long, QualityTier>>()
        var t = 0L
        while (t <= 120_000) {
            g.update(t, lateAt(tier))?.let { tier = it; changes += t to it }
            t += 500
        }
        assertEquals(QualityTier.L1, changes[0].second)
        assertEquals(QualityTier.L2, changes[1].second)
        // after 10 s calm up once to L1, too slow there again → back to L2
        assertEquals(QualityTier.L1, changes[2].second)
        assertEquals(QualityTier.L2, changes[3].second)
        // the next attempt only after 20 s, then 40 s: fewer stutters from tier changes
        assertEquals(20_000.0, (changes[4].first - changes[3].first).toDouble(), 1_000.0)
        assertEquals(40_000L.toDouble(), (changes[6].first - changes[5].first).toDouble(), 1_000.0)
    }

    /** 33–34 ms at 33.3 ms: no window too slow, no late frames, the tier stays. */
    @Test
    fun thirtyThreeMsFramesStayAtFullQuality() {
        val g = QualityGovernor()
        assertEquals(emptyList<QualityTier>(), run(g, 0, 60_000, 0.0))
    }

    /**
     * Emulator (round 3): 18–24 ms per frame at 30 fps, 7 % single outliers, thermal forecast permanently 0.90. Formerly
     * "Quality tier L1 (… late 0 %, headroom 0.90)", then L2 and L3 at an interval of 2 s – triggered by the
     * headroom threshold 0.85, not by the beat. Now the tier stays.
     */
    @Test
    fun emulatorOutliersAndHeadroomNinetyStayAtFullQuality() {
        val g = QualityGovernor()
        var t = 0L
        while (t <= 60_000) {
            assertNull(g.update(t, if ((t / 500) % 2 == 0L) 0.07 else 0.0, headroom = 0.90f))
            t += 500
        }
        assertEquals(QualityTier.L0, g.tier)
    }

    @Test
    fun severeHeatWinsEvenWhileDeveloping() {
        val g = QualityGovernor()
        assertEquals(QualityTier.L3, g.update(0, 0.0, thermal = QualityGovernor.Thermal.SEVERE, busy = true))
    }
}
