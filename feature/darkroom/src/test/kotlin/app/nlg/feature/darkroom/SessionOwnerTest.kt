package app.nlg.feature.darkroom

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
class SessionOwnerTest {
    private class Fake(val id: Int)

    private val events: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val closed: MutableList<Fake> = Collections.synchronizedList(mutableListOf())
    private val owner = SessionOwner<Fake>(Dispatchers.Default.limitedParallelism(1)) {
        events += "close ${it.id}"
        closed += it
    }

    private fun CountDownLatch.waitShort() = assertTrue(await(5, TimeUnit.SECONDS))

    @Test fun openAndLeaveClosesOnce() = runBlocking {
        val s = owner.open { Fake(1) }
        assertEquals(1, owner.withSession { it.id })
        owner.release().join()
        assertEquals(listOf(s), closed)
        // After that: the caller is canceled, the block does not run
        val late = launch { owner.withSession { events += "late" } }
        late.join()
        assertTrue(late.isCancelled)
        assertEquals(listOf("close 1"), events)
    }

    @Test fun leavingWhileOpeningClosesAfterOpen() = runBlocking {
        val opening = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val caller = launch(Dispatchers.Default) {
            owner.open {
                opening.countDown()
                finish.await()
                events += "opened"
                Fake(2)
            }
            events += "caller resumed"  // must not happen anymore after the cancellation
        }
        opening.waitShort()
        caller.cancel()  // leave the screen while the raw loads
        val closing = owner.release()
        finish.countDown()
        withTimeout(5_000) { closing.join(); caller.join() }
        assertEquals(listOf("opened", "close 2"), events)
        assertEquals(1, closed.size)
    }

    @Test fun leavingCancelsRunningRenderAndClosesAfterIt() = runBlocking {
        owner.open { Fake(3) }
        val rendering = CountDownLatch(1)
        val finish = CountDownLatch(1)
        var renders = 0
        val render = launch(Dispatchers.Default) {
            while (true) {
                owner.withSession {
                    renders++
                    events += "render ${it.id}"
                    rendering.countDown()
                    finish.await()
                }
            }
        }
        rendering.waitShort()
        val closing = owner.release()
        assertTrue(render.isCancelled)
        finish.countDown()
        withTimeout(5_000) { closing.join(); render.join() }
        assertEquals(1, renders)
        assertEquals(listOf("render 3", "close 3"), events)  // closing only after the running block
    }

    @Test fun leavingTwiceClosesOnce() = runBlocking {
        owner.open { Fake(4) }
        val a = owner.release()
        val b = owner.release()
        assertTrue(a === b)
        a.join()
        owner.release().join()
        assertEquals(1, closed.size)
    }

    @Test fun leavingBeforeOpenNeverOpens() = runBlocking {
        owner.release().join()
        var opened = false
        assertNull(owner.open { opened = true; Fake(5) })
        assertTrue(!opened)
        assertTrue(closed.isEmpty())
    }

    @Test fun postAfterLeavingDoesNotTouchSession() = runBlocking {
        owner.open { Fake(6) }
        owner.release().join()
        owner.post { events += "post" }
        kotlinx.coroutines.delay(50)  // give a post that wrongly still runs time
        assertEquals(listOf("close 6"), events)
    }
}
