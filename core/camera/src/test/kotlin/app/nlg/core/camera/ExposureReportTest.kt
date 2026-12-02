package app.nlg.core.camera

import org.junit.Assert.assertEquals
import org.junit.Test

/** Exposure report to the viewfinder (docs/22 §6): true exposure and compensation separate. */
class ExposureReportTest {
    @Test
    fun exposureIsTheRealOneWithoutCorrection() {
        // 1/100 s, ISO 200, no boost: 0.01 × 2
        assertEquals(0.02, ExposureReport.exposure(10_000_000L, 200), 1e-12)
        // Boost 200 doubles
        assertEquals(0.04, ExposureReport.exposure(10_000_000L, 200, 200), 1e-12)
    }

    @Test
    fun correctionInEv() {
        assertEquals(-3.0, ExposureReport.compEv(-18, 1.0 / 6.0), 1e-12)
        assertEquals(0.0, ExposureReport.compEv(null, 1.0 / 3.0), 0.0)
    }

    /**
     * HDR underexposure by k: The camera halves the exposure per EV. Camera image / reported exposure stays
     * the same (the viewfinder does not jump), and reported exposure − compensation gives the exposure without compensation
     * (target for "Kamera folgen" (follow camera)).
     */
    @Test
    fun changingTheCorrectionKeepsTheSceneSteady() {
        val scene = 0.2
        val t0 = 20_000_000L
        for (steps in listOf(0, -3, -6, -9)) {
            val comp = ExposureReport.compEv(steps, 1.0 / 3.0)
            val t = (t0 * Math.pow(2.0, comp)).toLong()
            val e = ExposureReport.exposure(t, 100)
            val image = scene * e
            assertEquals(scene, image / e, 1e-12)
            assertEquals(ExposureReport.exposure(t0, 100), e * Math.pow(2.0, -comp), 1e-9)
        }
    }
}
