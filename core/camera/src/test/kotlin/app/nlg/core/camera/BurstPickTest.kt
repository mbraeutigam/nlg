package app.nlg.core.camera

import org.junit.Assert.assertEquals
import org.junit.Test

/** Selection of the series from the ring buffer ([BurstPick]). */
class BurstPickTest {
    private fun pick(ts: List<Long>, count: Int, from: Long = Long.MIN_VALUE, module: (Long) -> String? = { null }) =
        BurstPick.pick(ts, count, from, module)

    @Test
    fun newestFramesOldestFirst() {
        val p = pick(listOf(1L, 2, 3, 4, 5, 6, 7, 8), 4)
        assertEquals(listOf(4, 5, 6, 7), p.keep)
        assertEquals(0, p.otherModule)
    }

    @Test
    fun fewerFramesThanWanted() {
        assertEquals(listOf(0, 1), pick(listOf(10L, 20), 6).keep)
        assertEquals(emptyList<Int>(), pick(emptyList(), 6).keep)
    }

    @Test
    fun staleFramesBeforeRingStartAreSkipped() {
        // Three stale frames from before the previous series, then three of the new continuous request (from 100)
        val ts = listOf(10L, 20, 30, 100, 110, 120)
        assertEquals(listOf(3, 4, 5), pick(ts, 6, from = 100).keep)
        assertEquals(listOf(4, 5), pick(ts, 2, from = 100).keep)
        // Without the limit the old ones would come along
        assertEquals(listOf(0, 1, 2, 3, 4, 5), pick(ts, 6).keep)
    }

    @Test
    fun nothingBeforeFirstFrameOfNewRequest() {
        assertEquals(emptyList<Int>(), pick(listOf(10L, 20), 6, from = Long.MAX_VALUE).keep)
    }

    @Test
    fun onlyFramesOfTriggerModule() {
        val modules = mapOf(1L to "wide", 2L to "wide", 3L to "main", 4L to "main", 5L to "main")
        val p = pick(listOf(1L, 2, 3, 4, 5), 5) { modules[it] }
        assertEquals(listOf(2, 3, 4), p.keep)
        assertEquals(2, p.otherModule)
    }

    @Test
    fun moduleFilterOnlyAmongPicked() {
        // The older frame of the other module lies outside the wanted number: it does not count as discarded
        val modules = mapOf(1L to "wide", 2L to "main", 3L to "main")
        val p = pick(listOf(1L, 2, 3), 2) { modules[it] }
        assertEquals(listOf(1, 2), p.keep)
        assertEquals(0, p.otherModule)
    }

    @Test
    fun ringLimitedByMemoryBudget() {
        assertEquals(6, BurstPick.ringFrames(6, 4032L * 3024))  // 12 MP: 24 MB per frame, fits
        assertEquals(3, BurstPick.ringFrames(6, 8160L * 6144))  // 50 MP: 100 MB per frame
        assertEquals(2, BurstPick.ringFrames(6, 16320L * 12288))  // 200 MP: at least 2
        assertEquals(0, BurstPick.ringFrames(0, 8160L * 6144))  // ring off stays off
        assertEquals(6, BurstPick.ringFrames(6, 0))  // size unknown
    }
}
