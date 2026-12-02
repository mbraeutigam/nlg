package app.nlg.core.media

import app.nlg.core.engine.DeviceLostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** After a Vulkan device loss the developer is recreated once and the job runs again (audit 2026-12-02). */
class DeveloperHolderTest {
    private class Fake(val id: Int) : AutoCloseable {
        var lost = false
        var closed = false
        override fun close() { closed = true }
    }

    private val created = mutableListOf<Fake>()
    private val holder = DeveloperHolder({ Fake(created.size).also { created += it } }, { it.lost })

    @Test fun reusesTheDeveloperWhileItWorks() {
        assertEquals(0, holder.use { it.id })
        assertEquals(0, holder.use { it.id })
        assertEquals(1, created.size)
    }

    @Test fun recreatesOnceAndRetriesAfterDeviceLoss() {
        val first = holder.get()
        val result = holder.use { d ->
            if (d === first) { d.lost = true; throw DeviceLostException("develop: device lost: x") }
            "ok ${d.id}"
        }
        assertEquals("ok 1", result)
        assertTrue(first.closed)
        assertEquals(2, created.size)
    }

    @Test fun secondFailureGoesToTheCaller() {
        var calls = 0
        try {
            holder.use { d -> calls++; d.lost = true; throw DeviceLostException("render: device lost: x") }
            fail("expected DeviceLostException")
        } catch (_: DeviceLostException) {
        }
        assertEquals(2, calls)
        assertEquals(2, created.size)
        // The next job starts with a new developer, as the last one is lost as well
        assertEquals(2, holder.use { it.id })
    }

    @Test fun otherErrorsAreNotRetried() {
        var calls = 0
        try {
            holder.use<Unit> { calls++; throw IllegalStateException("develop: bad file") }
            fail("expected IllegalStateException")
        } catch (e: IllegalStateException) {
            assertTrue(e !is DeviceLostException)
        }
        assertEquals(1, calls)
        assertEquals(1, created.size)
    }

    @Test fun lossSeenElsewhereIsReplacedAtTheNextUse() {
        val first = holder.get()
        first.lost = true  // e.g. a darkroom render hit the loss
        val second = holder.get()
        assertTrue(first.closed)
        assertSame(second, holder.get())
    }
}
