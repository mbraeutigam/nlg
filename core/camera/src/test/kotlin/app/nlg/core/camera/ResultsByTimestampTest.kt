package app.nlg.core.camera

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Merging of image and capture data via the timestamp ([ResultsByTimestamp]). */
class ResultsByTimestampTest {

    @Test
    fun resultBeforeWaitingIsReturnedAtOnce() = runBlocking {
        val r = ResultsByTimestamp<String>(8)
        r.put(10, "a")
        assertEquals("a", r.awaitBlocking(10, 0))
        assertTrue(10L in r)
        assertEquals(10L, r.lastTimestamp())
    }

    @Test
    fun resultAfterWaitingWakesTheCoroutine() = runBlocking {
        val r = ResultsByTimestamp<String>(8)
        val waiting = async { r.awaitAll(listOf(1, 2), 2_000) }
        delay(50)
        r.put(2, "b")
        r.put(1, "a")
        assertEquals(listOf("a", "b"), waiting.await())
    }

    @Test
    fun resultAfterWaitingWakesTheBlockedThread() {
        val r = ResultsByTimestamp<String>(8)
        val worker = Executors.newSingleThreadExecutor()
        try {
            val f = worker.submit<String?> { r.awaitBlocking(5, 2_000) }
            Thread.sleep(50)
            r.put(4, "x")  // different timestamp wakes up, but delivers nothing
            r.put(5, "y")
            assertEquals("y", f.get(2, TimeUnit.SECONDS))
        } finally {
            worker.shutdownNow()
        }
    }

    @Test
    fun timeoutGivesNull() = runBlocking {
        val r = ResultsByTimestamp<String>(8)
        r.put(1, "a")
        val t0 = System.nanoTime()
        assertEquals(listOf("a", null), r.awaitAll(listOf(1, 2), 30))
        assertNull(r.awaitBlocking(2, 30))
        assertTrue(System.nanoTime() - t0 >= 60_000_000L)
        // After the timeout nobody is registered anymore; later results land normally in the store
        r.put(2, "b")
        assertEquals("b", r[2])
    }

    @Test
    fun oldestAreEvictedBeyondCapacity() {
        val r = ResultsByTimestamp<Int>(3)
        for (ts in 1L..5L) r.put(ts, ts.toInt())
        assertFalse(1L in r)
        assertFalse(2L in r)
        assertEquals(listOf(3, 4, 5), (1L..5L).mapNotNull { r[it] })
    }

    @Test
    fun protectedEntriesStayUpToHardCapacity() {
        val r = ResultsByTimestamp<Int>(softCapacity = 2, hardCapacity = 4)
        // From timestamp 2 on the images are still in the ring: keep up to 4 entries
        for (ts in 1L..4L) r.put(ts, ts.toInt(), protectFrom = 2)
        assertEquals(listOf(2, 3, 4), (1L..4L).mapNotNull { r[it] })
        r.put(5, 5, protectFrom = 2)
        r.put(6, 6, protectFrom = 2)  // above the hard limit: protected ones drop out too
        assertEquals(listOf(3, 4, 5, 6), (1L..6L).mapNotNull { r[it] })
        r.put(7, 7)  // without protection back to the soft limit
        assertEquals(listOf(6, 7), (1L..7L).mapNotNull { r[it] })
    }

    @Test
    fun waiterGetsResultEvenIfItIsEvictedRightAway() = runBlocking {
        val r = ResultsByTimestamp<Int>(1)
        val waiting = async { r.awaitAll(listOf(1), 2_000) }
        delay(50)
        r.put(1, 1)
        r.put(2, 2)  // evicts 1 immediately
        assertNull(r[1])
        assertEquals(listOf(1), waiting.await())
    }
}
