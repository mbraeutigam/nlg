package app.nlg.feature.viewfinder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoomScaleTest {
    private val pixel = ZoomScale(0.5f, 30f, listOf(0.5f, 1f, 2f, 4.3f))

    @Test
    fun ticksFineToTwoThenHalfSteps() {
        val v = pixel.ticks.map { it.value }
        assertEquals(0.5f, v.first(), 1e-4f)
        assertTrue(v.any { kotlin.math.abs(it - 1.3f) < 1e-4f })
        assertTrue(v.none { it > 2f && it < 2.5f - 1e-4f })
        assertTrue(v.any { kotlin.math.abs(it - 4.3f) < 1e-4f } && v.any { kotlin.math.abs(it - 4.5f) < 1e-4f })
        assertEquals(30f, v.last(), 1e-4f)
        assertEquals(listOf(0.5f, 1f, 2f, 4.3f), pixel.ticks.filter { it.major }.map { it.value })
    }

    @Test
    fun dragIsLogarithmicAndRightZoomsIn() {
        assertEquals(4f, pixel.drag(1f, 1f), 1e-4f)  // whole width = two doublings
        assertEquals(0.5f, pixel.drag(1f, -0.5f), 1e-4f)
        assertEquals(0.5f, pixel.drag(1f, -3f), 1e-4f)  // limited at the end
    }

    @Test
    fun snapsNearStopsOnly() {
        assertEquals(1f, pixel.snap(1.025f), 1e-6f)
        assertEquals(2f, pixel.snap(1.95f), 1e-6f)
        assertEquals(1.1f, pixel.snap(1.1f), 1e-6f)
    }

    @Test
    fun strongTickAtStopsAndEnds() {
        assertTrue(pixel.strong(0.9f, 1.1f))  // crossed 1×
        assertTrue(pixel.strong(1.2f, 1f))    // snapped to 1×
        assertFalse(pixel.strong(1f, 1.1f))   // away from the step
        assertFalse(pixel.strong(1.2f, 1.3f))
        assertTrue(pixel.strong(0.6f, 0.5f))  // end
        assertFalse(pixel.strong(1f, 1f))
    }

    @Test
    fun tickIndexCountsLines() {
        assertTrue(pixel.tickIndex(1.05f) > pixel.tickIndex(0.95f))
        assertEquals(pixel.tickIndex(1.01f), pixel.tickIndex(1.05f))
    }
}
