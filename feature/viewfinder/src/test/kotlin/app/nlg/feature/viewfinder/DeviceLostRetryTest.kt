package app.nlg.feature.viewfinder

import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceLostRetryTest {
    @Test
    fun firstRebuildRunsAtOnce() {
        assertEquals(0L, DeviceLostRetry(5_000).reserve(12_345))
    }

    @Test
    fun atMostOneRebuildPerInterval() {
        val r = DeviceLostRetry(5_000)
        assertEquals(0L, r.reserve(1_000))
        assertEquals(4_000L, r.reserve(2_000))   // next slot at 6 000
        assertEquals(5_000L, r.reserve(6_000))   // slot 6 000 taken: 11 000
        assertEquals(0L, r.reserve(20_000))      // long after the last one: at once
    }
}
