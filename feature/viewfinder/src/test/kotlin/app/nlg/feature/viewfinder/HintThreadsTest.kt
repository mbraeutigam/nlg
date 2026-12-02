package app.nlg.feature.viewfinder

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HintThreadsTest {
    @Test
    fun firstFrameOfACameraRequestsASessionOnce() {
        val h = HintThreads()
        assertFalse(h.request(0))  // thread ID still unknown
        assertTrue(h.request(101))
        assertFalse(h.request(101))
        assertFalse(h.request(101))
    }

    @Test
    fun newCameraThreadRequestsANewSession() {
        val h = HintThreads()
        assertTrue(h.request(101))
        h.reset()  // camera switch: stopCamera
        assertTrue(h.request(202))
        assertFalse(h.request(202))
    }

    @Test
    fun differentThreadWithoutResetStillRequestsANewSession() {
        val h = HintThreads()
        assertTrue(h.request(101))
        assertTrue(h.request(202))
    }

    @Test
    fun lateFrameOfTheOldCameraDoesNotBlockTheNewOne() {
        val h = HintThreads()
        assertTrue(h.request(101))
        h.reset()
        assertTrue(h.request(101))  // last frame of the old camera after stopCamera (the controller discards it)
        assertTrue(h.request(202))
    }

    @Test
    fun sameThreadAfterResetRequestsAgain() {
        val h = HintThreads()
        assertTrue(h.request(101))
        h.reset()
        assertTrue(h.request(101))
    }
}
