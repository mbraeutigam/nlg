package app.nlg.feature.viewfinder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DoubleExposureTest {
    @Test
    fun offHasNoEvs() {
        assertNull(DoubleExposure.evs(null, 1f))
    }

    @Test
    fun equalWeightsSplitTheLightEvenly() {
        val (last, earlier) = DoubleExposure.evs(2, 0f)!!
        assertEquals(-1.0, last, 1e-9)
        assertEquals(-1.0, earlier, 1e-9)
    }

    @Test
    fun balanceShiftsSymmetricallyAroundTheMean() {
        val n = 3
        val (last, earlier) = DoubleExposure.evs(n, 2f)!!
        val base = -kotlin.math.ln(3.0) / kotlin.math.ln(2.0)
        assertEquals(base + 1.0, last, 1e-9)
        assertEquals(base - 1.0, earlier, 1e-9)
        assertEquals(2.0, last - earlier, 1e-9)
    }
}
