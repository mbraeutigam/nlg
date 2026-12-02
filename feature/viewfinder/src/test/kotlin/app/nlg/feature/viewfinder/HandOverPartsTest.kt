package app.nlg.feature.viewfinder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Multiple exposure: the parts leave pending.json before the recipe that uses them is written (audit finding 7). */
class HandOverPartsTest {
    @Test fun partsLeavePendingBeforeTheRecipeIsWritten() {
        val steps = mutableListOf<String>()
        val r = handOverParts(takeOff = { steps += "takeOff" }, putBack = { steps += "putBack" }) { steps += "write"; 7 }
        assertEquals(7, r)
        assertEquals(listOf("takeOff", "write"), steps)
    }

    @Test fun failedRecipePutsThePartsBack() {
        val steps = mutableListOf<String>()
        val e = runCatching {
            handOverParts<Unit>(takeOff = { steps += "takeOff" }, putBack = { steps += "putBack" }) { error("disk full") }
        }.exceptionOrNull()
        assertEquals("disk full", e?.message)
        assertEquals(listOf("takeOff", "putBack"), steps)
    }

    @Test fun failedTakeOffPutsBackAndWritesNothing() {
        val steps = mutableListOf<String>()
        val e = runCatching {
            handOverParts(takeOff = { error("pending.json") }, putBack = { steps += "putBack"; error("again") }) { steps += "write" }
        }.exceptionOrNull()
        // The first failure counts, a failing putBack does not hide it
        assertEquals("pending.json", e?.message)
        assertTrue("write" !in steps)
        assertEquals(listOf("putBack"), steps)
    }
}
