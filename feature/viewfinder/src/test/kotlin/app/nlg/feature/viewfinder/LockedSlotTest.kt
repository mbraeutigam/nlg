package app.nlg.feature.viewfinder

import org.junit.Assert.assertEquals
import org.junit.Test

class LockedSlotTest {
    /** Stand-in for the hint session: throws when used after close, as the platform session may. */
    private class FakeSession {
        var closed = false
        var reports = 0
        fun close() { closed = true }
        fun report() { check(!closed) { "closed" }; reports++ }
    }

    @Test fun reportAfterCloseDoesNotThrow() {
        val slot = LockedSlot<FakeSession> { it.close() }
        val s = FakeSession()
        slot.set(s)
        slot.use { it.report() }
        slot.set(null)  // stopHints on the main thread
        slot.use { it.report() }  // late frame on the preview thread
        assertEquals(1, s.reports)
    }

    @Test fun replacingClosesTheOldSession() {
        val slot = LockedSlot<FakeSession> { it.close() }
        val a = FakeSession()
        slot.set(a)
        slot.set(FakeSession())
        assertEquals(true, a.closed)
    }

    @Test fun concurrentReportAndClose() {
        repeat(200) {
            val slot = LockedSlot<FakeSession> { it.close() }
            slot.set(FakeSession())
            var error: Throwable? = null
            val t = Thread { runCatching { repeat(1_000) { slot.use { s -> s.report() } } }.onFailure { e -> error = e } }
            t.start()
            slot.set(null)
            t.join()
            assertEquals(null, error)
        }
    }
}
