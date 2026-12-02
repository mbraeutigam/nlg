package app.nlg.core.media

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDateTime

/** A failed frame keeps the roll in the lab for a retry, but not forever (audit 2026-12-01). */
class LabRetryTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun failedPassesAreRetriedUpToTheLimit() {
        assertTrue(labFinishes(failed = false, attempts = 0))
        assertTrue(labFinishes(failed = false, attempts = 7))
        assertFalse(labFinishes(failed = true, attempts = 0))
        assertFalse(labFinishes(failed = true, attempts = MAX_LAB_ATTEMPTS - 2))
        assertTrue(labFinishes(failed = true, attempts = MAX_LAB_ATTEMPTS - 1))
        assertTrue(labFinishes(failed = true, attempts = MAX_LAB_ATTEMPTS + 5))
    }

    /** A frame that crashes the process (SIGSEGV, kill by the system) ends every pass before it returns (audit finding 4). */
    @Test fun passesThatEndWithTheProcessStopAutomaticDevelopment() {
        val dir = tmp.newFolder("rolls")
        val r = RollStore(dir).load("orange400", "neutral", 2, 0.0, LocalDateTime.of(2026, 12, 1, 9, 0))
        RollStore(dir).toLab(r.id)
        var crashes = 0
        while (true) {
            // New process per start: only what is on disk counts
            val attempts = RollStore(dir).labStarted(r.id).labAttempts - 1
            if (labGivesUp(attempts)) break
            crashes++  // the pass dies before labFinishes and before any save
        }
        assertEquals(MAX_LAB_ATTEMPTS, crashes)
        assertFalse(labGivesUp(MAX_LAB_ATTEMPTS - 1))
        // A pass that gives up finishes the roll even with the frames left open
        assertTrue(labFinishes(failed = true, attempts = MAX_LAB_ATTEMPTS))
    }

    @Test fun attemptsAreCountedOnTheRollAndOlderRollsStillLoad() {
        val store = RollStore(tmp.newFolder("rolls"))
        val r = store.load("orange400", "neutral", 2, 0.0, LocalDateTime.of(2026, 12, 1, 9, 0))
        store.toLab(r.id)
        var passes = 0
        // As in RollService.labPass: count at the start, until a failed pass may finish the roll
        while (true) {
            passes++
            if (labFinishes(true, store.labStarted(r.id).labAttempts - 1)) break
        }
        assertEquals(MAX_LAB_ATTEMPTS, passes)
        assertEquals(Roll.State.IN_LAB, store.get(r.id)!!.state)
        assertEquals(MAX_LAB_ATTEMPTS, store.get(r.id)!!.labAttempts)
        // Success resets the count
        assertEquals(0, store.developed(r.id, null).labAttempts)

        // Rolls of older versions have no field; a roll without failures writes none
        val old = r.toJson().apply { remove("labAttempts") }
        assertEquals(0, Roll.fromJson(old).labAttempts)
        assertFalse(r.toJson().has("labAttempts"))
        assertEquals(2, Roll.fromJson(JSONObject(r.copy(labAttempts = 2).toJson().toString())).labAttempts)
    }
}
