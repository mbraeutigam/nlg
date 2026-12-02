package app.nlg.feature.darkroom

import app.nlg.core.engine.DarkroomSession
import org.junit.Assert.assertEquals
import org.junit.Test

/** Focus point from the cropped preview (3:2 from 4:3) in fractions of the whole image, per orientation. */
class DarkroomCropTest {
    // Emulator: 1280 × 960 before rotating, 3:2 → 1280 × 853 (output_crop of the engine)
    private fun info(orientation: Int) = DarkroomSession.Info(1280, 853, orientation, 5500.0, 5500.0, "original", 1280, 960)

    private fun check(orientation: Int, fx: Double, fy: Double, ex: Double, ey: Double) {
        val (x, y) = uncroppedFraction(fx, fy, info(orientation))
        assertEquals("x, orientation $orientation", ex, x, 1e-9)
        assertEquals("y, orientation $orientation", ey, y, 1e-9)
    }

    @Test
    fun landscapeCropsTopAndBottom() {
        val k = 853.0 / 960.0
        for (o in listOf(1, 3)) {
            check(o, 0.5, 0.5, 0.5, 0.5)
            check(o, 0.0, 0.0, 0.0, 0.5 - 0.5 * k)
            check(o, 1.0, 1.0, 1.0, 0.5 + 0.5 * k)
        }
    }

    @Test
    fun portraitCropsLeftAndRight() {
        val k = 853.0 / 960.0
        for (o in listOf(6, 8)) {
            check(o, 0.5, 0.5, 0.5, 0.5)
            check(o, 0.0, 0.0, 0.5 - 0.5 * k, 0.0)
            check(o, 1.0, 1.0, 0.5 + 0.5 * k, 1.0)
        }
    }

    @Test
    fun withoutCropUnchanged() {
        val (x, y) = uncroppedFraction(0.2, 0.7, DarkroomSession.Info(1280, 960, 6, 0.0, 0.0, ""))
        assertEquals(0.2, x, 1e-12)
        assertEquals(0.7, y, 1e-12)
    }
}
