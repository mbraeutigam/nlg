package app.nlg.core.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Early exposure report to the viewfinder (docs/22 §6). */
class EarlyExposureTest {
    @Test
    fun frameNumbersMapToTimestamps() {
        val e = EarlyExposure(capacity = 3)
        e.started(1, 100)
        e.started(2, 133)
        assertEquals(133L, e.timestampOf(2))
        e.started(3, 166)
        e.started(4, 200)  // evicts frame 1
        assertNull(e.timestampOf(1))
        assertEquals(200L, e.timestampOf(4))
    }

    @Test
    fun exposureOnlyWhenComplete() {
        assertEquals(0.02, EarlyExposure.exposureOf(10_000_000L, 200, 100, true)!!, 1e-12)
        assertEquals(0.04, EarlyExposure.exposureOf(10_000_000L, 200, 200, true)!!, 1e-12)
        assertNull(EarlyExposure.exposureOf(null, 200, 100, true))
        assertNull(EarlyExposure.exposureOf(10_000_000L, null, 100, true))
        // Boost missing in the partial result, but the camera reports it: better no early report
        assertNull(EarlyExposure.exposureOf(10_000_000L, 200, null, true))
        assertEquals(0.02, EarlyExposure.exposureOf(10_000_000L, 200, null, false)!!, 1e-12)
    }
}
