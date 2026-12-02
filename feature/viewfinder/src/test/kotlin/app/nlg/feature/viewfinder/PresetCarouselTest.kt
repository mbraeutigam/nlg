package app.nlg.feature.viewfinder

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.CoroutineScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Collections

/** Preset carousel (docs/17 §6): candidate in the center, baking without a jam. */
class PresetCarouselTest {
    @Test
    fun candidateIsTheItemNearestToTheCenter() {
        // Viewport with inner padding: center at 0, entries from 0 to the right
        val items = listOf(ItemSpan(0, -300, 120), ItemSpan(1, -176, 200), ItemSpan(2, 28, 90), ItemSpan(3, 122, 150))
        assertEquals(2, carouselCenter(items, 0f))       // middle of 1 at −76, of 2 at 73: 2 is nearer
        assertEquals(1, carouselCenter(items, -60f))
        assertEquals(0, carouselCenter(items, -1000f))   // edge: first entry
        assertEquals(3, carouselCenter(items, 1000f))    // edge: last entry
    }

    @Test
    fun unequalWidthsUseTheItemCenters() {
        // A wide entry on the left reaches nearer to the center, but its middle is farther away
        val items = listOf(ItemSpan(4, -400, 390), ItemSpan(5, -6, 60))
        assertEquals(5, carouselCenter(items, 0f))
    }

    @Test
    fun snapsToTheViewportCenterWithUnequalPadding() {
        // Bar 1000 px, front margin 300 (long first name), back 450 ("+ Neu" (+ New)); entry 200 px.
        // The offset counts from the end of the front margin: middle of the entry = 300 + offset + 100 = 500 (middle of the bar)
        val offset = ViewportCenter.position(1000, 200, 300, 450, 3, 10)
        assertEquals(500, 300 + offset + 100)
    }

    @Test
    fun noItemsNoCandidate() = assertNull(carouselCenter(emptyList(), 0f))

    @Test
    fun neighborsNearestFirstWithinBounds() {
        assertEquals(listOf(6, 4, 7, 3), neighborOrder(5, 2, 10))
        assertEquals(listOf(1, 2), neighborOrder(0, 2, 10))   // start
        assertEquals(listOf(8, 7), neighborOrder(9, 2, 10))   // end
        assertEquals(emptyList<Int>(), neighborOrder(0, 2, 1))
    }

    @Test
    fun latestWinsDropsWaitingJobs() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default)
        val worker = LatestWins(scope)
        val ran = Collections.synchronizedList(mutableListOf<Int>())
        val release = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val done = CompletableDeferred<Unit>()
        worker.submit { started.complete(Unit); release.await(); ran += 0 }  // runs, is not canceled
        withTimeout(2_000) { started.await() }
        for (i in 1..5) worker.submit { ran += i; if (i == 5) done.complete(Unit) }  // swiping over five entries
        release.complete(Unit)
        withTimeout(2_000) { done.await() }
        assertEquals(listOf(0, 5), ran.toList())
        scope.cancel()
    }

    @Test
    fun workerSurvivesAFailingJob() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default)
        val worker = LatestWins(scope)
        val done = CompletableDeferred<Unit>()
        worker.submit { error("Backen fehlgeschlagen") }
        Thread.sleep(50)
        worker.submit { done.complete(Unit) }
        withTimeout(2_000) { done.await() }
        scope.cancel()
    }
}
