package app.nlg.core.camera

import org.junit.Assert.assertEquals
import org.junit.Test

/** Measured effect of the exposure compensation (AppliedComp, docs/22 §6). */
class AppliedCompTest {
    private val frame = 33_333_333L

    @Test
    fun withoutCorrectionTheEffectIsZero() {
        val a = AppliedComp()
        for (i in 0 until 10) assertEquals(0.0, a.update(i * frame, 0.03 * (1 + i % 3), 0.0), 0.0)
    }

    @Test
    fun effectFollowsTheMeasuredExposureNotTheReportedCorrection() {
        val a = AppliedComp()
        a.update(0, 0.032, 0.0)
        // Camera reports −2⅔ EV immediately, but the exposure only drops over a few frames
        assertEquals(0.0, a.update(frame, 0.032, -8.0 / 3.0), 1e-9)
        assertEquals(-1.0, a.update(2 * frame, 0.016, -8.0 / 3.0), 1e-9)
        // actually darker than reported: limited to the reported compensation
        assertEquals(-8.0 / 3.0, a.update(3 * frame, 0.004, -8.0 / 3.0), 1e-9)
    }

    @Test
    fun ignoredCorrectionHasNoEffect() {
        val a = AppliedComp()
        a.update(0, 0.0315, 0.0)
        // Pixel: −1⅓ EV reported, exposure unchanged
        assertEquals(0.0, a.update(frame, 0.0325, -4.0 / 3.0), 1e-9)
        assertEquals(0.0, a.update(2 * frame, 0.0315, -4.0 / 3.0), 1e-9)
    }

    @Test
    fun afterTheWindowSceneChangesAreNotCountedAsCorrection() {
        val a = AppliedComp(windowNs = 10 * frame)
        a.update(0, 0.032, 0.0)
        a.update(frame, 0.008, -2.0)
        assertEquals(-2.0, a.ev, 1e-9)
        // Window over: darker scene, the AE exposes longer; the effect stays
        assertEquals(-2.0, a.update(20 * frame, 0.032, -2.0), 1e-9)
    }

    @Test
    fun goingBackToZeroRampsWithTheExposureAndEndsAtZero() {
        val a = AppliedComp(windowNs = 10 * frame)
        a.update(0, 0.032, 0.0)
        a.update(frame, 0.008, -2.0)
        a.update(20 * frame, 0.008, -2.0)
        // Compensation gone, the AE brightens slowly
        assertEquals(-2.0, a.update(21 * frame, 0.008, 0.0), 1e-9)
        assertEquals(-1.0, a.update(22 * frame, 0.016, 0.0), 1e-9)
        // exactly 0 after the window
        assertEquals(0.0, a.update(40 * frame, 0.020, 0.0), 0.0)
    }

    @Test
    fun positiveCorrectionFollowsTheMeasuredExposureToo() {
        val a = AppliedComp()
        a.update(0, 0.008, 0.0)
        // Brightening +2 EV: the AE exposes longer over a few frames
        assertEquals(0.0, a.update(frame, 0.008, 2.0), 1e-9)
        assertEquals(1.0, a.update(2 * frame, 0.016, 2.0), 1e-9)
        // brighter than reported: limited to the reported compensation
        assertEquals(2.0, a.update(3 * frame, 0.064, 2.0), 1e-9)
        // from +2 to HDR −1: the effect drops with the exposure
        assertEquals(2.0, a.update(4 * frame, 0.064, -1.0), 1e-9)
        assertEquals(0.0, a.update(5 * frame, 0.016, -1.0), 1e-9)
        assertEquals(-1.0, a.update(6 * frame, 0.008, -1.0), 1e-9)
    }

    @Test
    fun withoutReferenceTheReportedCorrectionCounts() {
        val a = AppliedComp()
        assertEquals(-1.0, a.update(0, 0.01, -1.0), 1e-9)
    }

    @Test
    fun lateReportsOfOlderFramesDoNotChangeTheEffect() {
        val a = AppliedComp()
        a.update(0, 0.032, 0.0)
        a.update(2 * frame, 0.016, -2.0)
        assertEquals(-1.0, a.update(frame, 0.001, 0.0), 1e-9)
    }
}
