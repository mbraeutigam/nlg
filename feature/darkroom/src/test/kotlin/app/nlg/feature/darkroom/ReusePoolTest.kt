package app.nlg.feature.darkroom

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

/** Reuse of the darkroom preview bitmaps (docs/49 KT-05), with plain objects instead of bitmaps. */
class ReusePoolTest {
    private class Buf(val size: Int)

    @Test
    fun reusesWithoutTouchingShownObjects() {
        val pool = ReusePool<Buf>()
        var made = 0
        var image: Buf? = null
        var before: Buf? = null
        val seen = LinkedHashSet<Buf>()
        repeat(50) {
            val b = pool.next(listOf(image, before), { it.size == 1 }) { made++; Buf(1) }
            assertNotSame("the shown image is never handed out", image, b)
            assertNotSame("before is never handed out", before, b)
            if (it > 0) assertNotSame("the image shown just before stays untouched", seen.last(), b)
            if (before == null) before = b
            image = b
            seen.remove(b)
            seen.add(b)
        }
        assertEquals("before, image and two free ones", 4, made)
    }

    @Test
    fun newSizeMakesNewObjects() {
        val pool = ReusePool<Buf>()
        repeat(4) { pool.next(emptyList(), { it.size == 1 }) { Buf(1) } }
        val b = pool.next(emptyList(), { it.size == 2 }) { Buf(2) }
        assertEquals(2, b.size)
        val c = pool.next(emptyList(), { it.size == 2 }) { Buf(2) }
        assertNotSame(b, c)
        val d = pool.next(emptyList(), { it.size == 2 }) { Buf(2) }
        assertSame("two free: the oldest is reused", b, d)
    }
}
