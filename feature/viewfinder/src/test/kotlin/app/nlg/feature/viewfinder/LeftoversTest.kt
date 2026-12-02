package app.nlg.feature.viewfinder

import app.nlg.feature.viewfinder.Leftovers.Entry
import app.nlg.core.media.DevelopService
import app.nlg.core.media.Recipe
import app.nlg.core.media.RecipeBokeh
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LeftoversTest {
    @get:Rule val tmp = TemporaryFolder()
    private val start = 1_000_000L
    private val old = start - 1
    private val new = start + 1

    @Test
    fun oldBurstAndTmpAreDeletedWithMergeLeftover() {
        val plan = Leftovers.plan(listOf(
            Entry("NLG_A.burst", directory = true, modified = old),
            Entry("NLG_A.dng", directory = false, modified = old),  // without recipe: aborted merge
            Entry("NLG_B.json.123.tmp", directory = false, modified = old),
            Entry("NLG_C.tmp", directory = true, modified = old),  // ZSL single image (captureDng)
        ), start) { true }
        assertEquals(listOf("NLG_A.burst", "NLG_A.dng", "NLG_B.json.123.tmp", "NLG_C.tmp"), plan.delete)
        assertEquals(emptyList<String>(), plan.develop)
    }

    @Test
    fun entriesOfThisProcessAreUntouched() {
        val plan = Leftovers.plan(listOf(
            Entry("NLG_A.burst", directory = true, modified = new),
            Entry("NLG_B.json.1.tmp", directory = false, modified = new),
            Entry("NLG_C.dng", directory = false, modified = new),
        ), start) { true }
        assertEquals(emptyList<String>(), plan.delete)
        assertEquals(emptyList<String>(), plan.develop)
    }

    @Test
    fun dngWithRecipeNextToBurstStays() {
        val plan = Leftovers.plan(listOf(
            Entry("NLG_A.burst", directory = true, modified = old),
            Entry("NLG_A.dng", directory = false, modified = old),
            Entry("NLG_A.json", directory = false, modified = old),
        ), start) { false }
        assertEquals(listOf("NLG_A.burst"), plan.delete)
    }

    @Test
    fun onlyUndevelopedDngsAreDeveloped() {
        val asked = mutableListOf<String>()
        val plan = Leftovers.plan(listOf(
            Entry("NLG_A.dng", directory = false, modified = old),
            Entry("NLG_B.dng", directory = false, modified = old),
            Entry("NLG_A_m1.exp", directory = false, modified = old),  // partial exposure: never develop
            Entry("pending.json", directory = false, modified = old),
            Entry("NLG_A.json", directory = false, modified = old),
        ), start) { asked += it; it == "NLG_A.dng" }
        assertEquals(listOf("NLG_A.dng"), plan.develop)
        assertEquals(emptyList<String>(), plan.delete)
        assertEquals(listOf("NLG_A.dng", "NLG_B.dng"), asked)  // only DNGs are looked up
    }

    @Test
    fun bokehWithoutDepthIsOpenUnlessDepthFailed() {
        val shot = Recipe(film = "warm400", output = "neutral", capturedAt = "2026-11-26T12:00:00Z",
            developed = mapOf("jpeg" to "content://media/external/images/media/1"))
        val bokeh = shot.copy(bokeh = RecipeBokeh("x", 2.0, 0.5, 0.5))
        // Process death after the first JPEG: depth and bokeh still missing
        assertTrue(Leftovers.open(bokeh, depthMissing = true, bokehPossible = true))
        assertFalse(Leftovers.open(bokeh, depthMissing = false, bokehPossible = true))
        // Without a depth model or bokeh in the engine every start would be in vain
        assertFalse(Leftovers.open(bokeh, depthMissing = true, bokehPossible = false))
        // Already failed: not again at every start
        val failed = bokeh.copy(developed = bokeh.developed + (DevelopService.DEPTH_FAILED to true))
        assertFalse(Leftovers.open(failed, depthMissing = true, bokehPossible = true))
        // Without bokeh only the missing JPEG counts
        assertFalse(Leftovers.open(shot, depthMissing = true, bokehPossible = true))
        assertTrue(Leftovers.open(shot.copy(developed = emptyMap()), depthMissing = true, bokehPossible = false))
        // Film rolls are continued by the roll, not by Leftovers
        assertFalse(Leftovers.open(bokeh.copy(roll = "r"), depthMissing = true, bokehPossible = true))
    }

    /** A capture that crashes the process is developed automatically at most twice (audit finding 4). */
    @Test
    fun automaticDevelopmentStopsAfterTwoTries() {
        var tries = emptyMap<String, Int>()
        val started = mutableListOf<List<String>>()
        // Every start: the counts are saved before the development, which then kills the process
        repeat(4) {
            val (now, next) = Leftovers.autoDevelop(listOf("NLG_A.dng", "NLG_B.dng"), tries)
            started += now
            tries = next
        }
        assertEquals(List(Leftovers.MAX_AUTO_TRIES) { listOf("NLG_A.dng", "NLG_B.dng") } +
            List(4 - Leftovers.MAX_AUTO_TRIES) { emptyList<String>() }, started)
        assertEquals(mapOf("NLG_A.dng" to 2, "NLG_B.dng" to 2), tries)
        // B was developed by hand (no longer open): its count drops out; a new capture starts at 0
        val (now, next) = Leftovers.autoDevelop(listOf("NLG_A.dng", "NLG_C.dng"), tries)
        assertEquals(listOf("NLG_C.dng"), now)
        assertEquals(mapOf("NLG_A.dng" to 2, "NLG_C.dng" to 1), next)
    }

    /** Orphaned partial exposures go after a day, referenced ones never (audit finding 17). */
    @Test
    fun onlyOldUnreferencedExposuresAreOrphaned() {
        val entries = listOf(
            Entry("NLG_A_m1.exp", directory = false, modified = old),  // in pending.json
            Entry("NLG_B_m1.exp", directory = false, modified = old),  // in a recipe
            Entry("NLG_C_m1.exp", directory = false, modified = old),  // orphaned
            Entry("NLG_D_m1.exp", directory = false, modified = new),  // orphaned, but too young
            Entry("NLG_E.dng", directory = false, modified = old),
            Entry("NLG_F.burst", directory = true, modified = old),
        )
        assertEquals(listOf("NLG_C_m1.exp"),
            Leftovers.orphanedExposures(entries, start, setOf("NLG_A_m1.exp", "NLG_B_m1.exp")))
    }

    @Test
    fun exposureReferencesComeFromPendingAndRecipes() {
        val dir = tmp.newFolder("shots")
        File(dir, "pending.json").writeText("""{"film":"f","output":"o","parts":[{"file":"A_m1.exp"},"A_m2.exp"]}""")
        File(dir, "NLG_B.json").writeText("""{"film":"f","output":"o","exposures":[{"file":"B_m1.exp"},"B_g1.exp"]}""")
        File(dir, "NLG_C.json").writeText("""{"film":"f","output":"o"}""")
        File(dir, Leftovers.AUTO_TRIES).writeText("""{"NLG_C.dng":1}""")
        assertEquals(setOf("A_m1.exp", "A_m2.exp", "B_m1.exp", "B_g1.exp"), Leftovers.exposureReferences(dir))
        // An unreadable recipe could reference anything: nothing counts as orphaned
        File(dir, "NLG_D.json").writeText("{\"film\":")
        assertNull(Leftovers.exposureReferences(dir))
    }
}
