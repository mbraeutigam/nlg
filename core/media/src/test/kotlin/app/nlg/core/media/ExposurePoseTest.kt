package app.nlg.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExposurePoseTest {
    private fun close(a: ExposurePose, b: ExposurePose) {
        assertEquals(b.dx, a.dx, 1e-9); assertEquals(b.dy, a.dy, 1e-9); assertEquals(b.rotDeg, a.rotDeg, 1e-6)
        assertEquals(b.mirror, a.mirror)
    }

    @Test fun backCameraRotatedNinety() {
        // Viewfinder rotates the raw by 90° clockwise: right in the viewfinder = top in the raw (y down: −y)
        close(ExposurePose(dx = 0.1).toRaw(90, false, 1.0), ExposurePose(dx = 0.0, dy = -0.1))
        // Rotation stays the same (rotations commute)
        close(ExposurePose(rotDeg = 10.0).toRaw(90, false, 1.0), ExposurePose(rotDeg = 10.0))
        // Mirroring about the vertical axis of the viewfinder = about the horizontal axis of the raw
        val m = ExposurePose(mirror = true).toRaw(90, false, 1.0)
        assertTrue(m.mirror); assertEquals(180.0, kotlin.math.abs(m.rotDeg), 1e-6)
    }

    @Test fun zoomCropShrinksShift() {
        close(ExposurePose(dx = 0.2).toRaw(0, false, 2.0), ExposurePose(dx = 0.1))
    }

    @Test fun frontCameraMirrorsRotationSense() {
        val p = ExposurePose(rotDeg = 15.0).toRaw(0, true, 1.0)
        assertFalse(p.mirror); assertEquals(-15.0, p.rotDeg, 1e-6)
        close(ExposurePose(dx = 0.1).toRaw(0, true, 1.0), ExposurePose(dx = -0.1))
    }

    @Test fun matrixRoundTrip() {
        for (mir in listOf(false, true)) for (deg in listOf(-170.0, -30.0, 0.0, 45.0, 120.0)) {
            val p = ExposurePose(0.0, 0.0, deg, mir)
            close(ExposurePose.fromMatrix(p.matrix(), 0.0, 0.0), p)
        }
    }
}
