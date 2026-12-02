package app.nlg.feature.viewfinder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameWindowTest {
    @Test
    fun lateShareCountsOnlyFramesSinceTheLastLook() {
        val w = FrameWindow()
        w.next(frames = 100, lateFrames = 50, developActive = 0, developStarted = 0)
        val (share, _) = w.next(frames = 120, lateFrames = 55, developActive = 0, developStarted = 0)
        assertEquals(0.25, share, 1e-9)
    }

    @Test
    fun noNewFramesMeansNoLateShare() {
        val w = FrameWindow()
        w.next(10, 2, 0, 0)
        assertEquals(0.0, w.next(10, 2, 0, 0).first, 1e-9)
    }

    @Test
    fun busyWhileDevelopingOrWhenADevelopmentStartedSinceTheLastLook() {
        val w = FrameWindow()
        assertFalse("first look without development", w.next(10, 0, 0, 3).second)
        assertTrue("development running", w.next(20, 0, 1, 3).second)
        assertTrue("since then a new one started", w.next(30, 0, 0, 4).second)
        assertFalse("ruhig", w.next(40, 0, 0, 4).second)
    }
}
