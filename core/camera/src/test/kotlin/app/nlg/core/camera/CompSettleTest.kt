package app.nlg.core.camera

import android.hardware.camera2.CaptureResult
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test

/** Settling after a change of the exposure compensation (docs/16 §4.2). */
class CompSettleTest {
    private val searching = CaptureResult.CONTROL_AE_STATE_SEARCHING
    private val converged = CaptureResult.CONTROL_AE_STATE_CONVERGED

    @Test
    fun statsWaitUntilTheNewCorrectionHasConverged() {
        val s = CompSettle()
        assertTrue(s.settled && s.statsAllowed(100))
        s.changed(-6, nowMs = 0)
        assertFalse(s.settled)
        assertFalse(s.statsAllowed(100))
        // Frame still with the old compensation, AE settled: does not count
        assertFalse(s.result(133, 0, converged, nowMs = 30))
        // new compensation, AE still searching
        assertFalse(s.result(166, -6, searching, nowMs = 60))
        assertFalse(s.statsAllowed(166))
        // new compensation and settled: from this frame on
        assertTrue(s.result(200, -6, converged, nowMs = 90))
        assertTrue(s.settled)
        assertEquals(200L, s.settledFromTs)
        assertFalse(s.statsAllowed(166))  // older frame in the ring buffer: still old exposure
        assertTrue(s.statsAllowed(200))
    }

    @Test
    fun timeLimitWhenTheAeNeverConverges() {
        val s = CompSettle(maxWaitMs = 1_500)
        s.changed(-3, nowMs = 1_000)
        assertFalse(s.result(1, -3, searching, nowMs = 2_000))
        assertTrue(s.result(2, -3, searching, nowMs = 2_500))
        assertTrue(s.statsAllowed(2))
    }

    @Test
    fun sameCorrectionChangesNothing() {
        val s = CompSettle()
        s.changed(0, nowMs = 0)
        assertTrue(s.settled)
        assertFalse(s.result(5, 0, converged, nowMs = 10))
        // without AE state the frame counts as settled
        s.changed(-3, nowMs = 20)
        assertTrue(s.result(6, -3, null, nowMs = 30))
    }
}
