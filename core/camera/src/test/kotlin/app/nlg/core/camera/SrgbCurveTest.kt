package app.nlg.core.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.pow

class SrgbCurveTest {
    /** Linear interpolation between the points, as the camera does (Camera2 TONEMAP_CURVE). */
    private fun interpolate(pts: FloatArray, x: Double): Double {
        for (i in 0 until pts.size / 2 - 1) {
            val x0 = pts[2 * i].toDouble(); val x1 = pts[2 * i + 2].toDouble()
            if (x <= x1) {
                val y0 = pts[2 * i + 1].toDouble(); val y1 = pts[2 * i + 3].toDouble()
                return y0 + (y1 - y0) * (x - x0) / (x1 - x0)
            }
        }
        return pts.last().toDouble()
    }

    @Test fun decodedErrorBelowOnePercent() {
        val pts = SrgbCurve.points(64)
        var worst = 0.0
        for (k in 0..3000) {
            val x = 0.001 * 1000.0.pow(k / 3000.0)  // 0.001 … 1, log spaced
            val back = SrgbCurve.decode(interpolate(pts, x))
            worst = maxOf(worst, abs(back - x) / x)
        }
        assertTrue("worst relative error $worst", worst < 0.01)
    }

    @Test fun endsAndMonotonic() {
        val pts = SrgbCurve.points(64)
        assertEquals(0f, pts[0], 0f); assertEquals(0f, pts[1], 0f)
        assertEquals(1f, pts[126], 1e-6f); assertEquals(1f, pts[127], 0f)
        for (i in 1 until 64) assertTrue(pts[2 * i] > pts[2 * i - 2])
    }
}
