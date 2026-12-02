package app.nlg.feature.viewfinder

import app.nlg.feature.viewfinder.LightFollow.Estimate
import app.nlg.feature.viewfinder.LightFollow.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rules of the light tracking in the viewfinder (estimate of the scene light and decision to rebake). */
class LightFollowTest {
    private val settled = Estimate(mired = 200.0, settled = true)

    // Baked at 5000 K (200 mired), last baked 10 s ago and panned
    private fun step(auto: Boolean = true, withoutLight: Boolean = false, light: Estimate = settled,
                     bakedCct: Double? = 5000.0, now: Long = 20_000, lastBake: Long = 10_000, lastPan: Long = 10_000) =
        LightFollow.step(auto, withoutLight, light, bakedCct, now, lastBake, lastPan)

    @Test
    fun unsettledValueOnlyKeptAsFallback() {
        val e = Estimate(mired = 250.0).next(300.0, cameraSettled = false)
        assertEquals(250.0, e.mired!!, 0.0)
        assertEquals(300.0, e.unsettledMired!!, 0.0)
        assertEquals(false, e.settled)
    }

    @Test
    fun unsettledValueIgnoredOnceSettled() {
        assertSame(settled, settled.next(300.0, cameraSettled = false))
    }

    @Test
    fun firstSettledValueReplacesThenSmooths() {
        val first = Estimate(mired = 250.0).next(300.0, cameraSettled = true)
        assertEquals(300.0, first.mired!!, 0.0)
        assertTrue(first.settled)
        val second = first.next(200.0, cameraSettled = true)
        assertEquals(0.7 * 300.0 + 0.3 * 200.0, second.mired!!, 1e-9)
    }

    @Test
    fun smoothingStartsFreshWithoutEstimate() {
        // After a camera switch (different color matrices) the estimate is missing, but the session has settled
        assertEquals(180.0, settled.copy(mired = null).next(180.0, cameraSettled = true).mired!!, 0.0)
    }

    @Test
    fun newSessionKeepsEstimateButNotSettled() {
        val e = settled.copy(unsettledMired = 300.0).newSession()
        assertEquals(200.0, e.mired!!, 0.0)
        assertEquals(false, e.settled)
        assertNull(e.unsettledMired)
    }

    @Test
    fun fallbackOnlyWithoutEstimate() {
        assertEquals(300.0, Estimate(unsettledMired = 300.0).withFallback().mired!!, 0.0)
        assertEquals(200.0, Estimate(mired = 200.0, unsettledMired = 300.0).withFallback().mired!!, 0.0)
        assertNull(Estimate().withFallback().mired)
    }

    @Test
    fun nothingWithFixedLightOrWithoutData() {
        val far = settled.copy(mired = 300.0)
        assertEquals(Step.None, step(auto = false, light = far))
        assertEquals(Step.None, step(light = far.copy(mired = null)))
        assertEquals(Step.None, step(light = far, bakedCct = null))
        // Baked without a light measurement: only with a settled value
        assertEquals(Step.None, step(withoutLight = true, light = far.copy(settled = false)))
    }

    @Test
    fun smallDifferenceMatches() {
        assertEquals(Step.Matches, step(light = settled.copy(mired = 209.9)))
        assertEquals(Step.Matches, step(withoutLight = true, light = settled.copy(mired = 190.1)))
        assertEquals(Step.Rebake, step(light = settled.copy(mired = 210.1)))
    }

    @Test
    fun waitsForIntervalAndPan() {
        val far = settled.copy(mired = 300.0)
        assertEquals(Step.Wait(1_500), step(light = far, now = 10_500, lastBake = 10_000, lastPan = 0))
        assertEquals(Step.Wait(700), step(light = far, now = 10_500, lastBake = 0, lastPan = 10_000))
        assertEquals(Step.Wait(1_500), step(light = far, now = 10_500, lastBake = 10_000, lastPan = 10_000))
        assertEquals(Step.Rebake, step(light = far, now = 12_000, lastBake = 10_000, lastPan = 10_800))
    }

    @Test
    fun firstLightIgnoresIntervalAndPan() {
        assertEquals(Step.Rebake, step(withoutLight = true, light = settled.copy(mired = 300.0), now = 10_100,
            lastBake = 10_000, lastPan = 10_050))
    }
}
