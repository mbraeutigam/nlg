package app.nlg.feature.viewfinder

import app.nlg.feature.viewfinder.Leftovers.Entry
import app.nlg.feature.viewfinder.Leftovers.Ready
import app.nlg.feature.viewfinder.Leftovers.Rescue
import org.junit.Assert.assertEquals
import org.junit.Test

/** Process death after the camera phase: `.burst` folders with the provisional recipe ([Leftovers.READY]). */
class LeftoversRescueTest {
    private val start = 1_000_000L
    private val old = start - 1
    private val new = start + 1

    @Test
    fun waitingCaptureIsRescuedFromTheReleaseFrame() {
        val asked = mutableListOf<String>()
        val plan = Leftovers.plan(listOf(
            Entry("NLG_A.burst", directory = true, modified = old),
        ), start, ready = { asked += it; Ready("frame5.dng") }) { true }
        assertEquals(listOf("NLG_A.burst"), asked)
        assertEquals(listOf(Rescue("NLG_A.burst", "NLG_A.dng", "frame5.dng")), plan.rescue)
        assertEquals(emptyList<String>(), plan.delete)
        assertEquals(emptyList<String>(), plan.develop)
    }

    @Test
    fun halfWrittenMergeIsReplacedByTheReleaseFrame() {
        val plan = Leftovers.plan(listOf(
            Entry("NLG_A.burst", directory = true, modified = old),
            Entry("NLG_A.dng", directory = false, modified = old),  // merge result without recipe, maybe incomplete
        ), start, ready = { Ready("frame5.dng") }) { true }
        assertEquals(listOf(Rescue("NLG_A.burst", "NLG_A.dng", "frame5.dng")), plan.rescue)
        assertEquals(emptyList<String>(), plan.delete)  // never deleted: the rename replaces it
        assertEquals(emptyList<String>(), plan.develop)  // developed after the rescue
    }

    @Test
    fun dngWithoutRecipeIsCompletedWhenTheFrameWasMoved() {
        // Single image or failed merge: the release frame was already renamed to the DNG, the recipe was not written yet
        val plan = Leftovers.plan(listOf(
            Entry("NLG_A.burst", directory = true, modified = old),
            Entry("NLG_A.dng", directory = false, modified = old),
        ), start, ready = { Ready(null) }) { true }
        assertEquals(listOf(Rescue("NLG_A.burst", "NLG_A.dng", null)), plan.rescue)
        assertEquals(emptyList<String>(), plan.delete)
    }

    @Test
    fun readyWithoutAnyFrameOrDngOnlyDeletesTheFolder() {
        val plan = Leftovers.plan(listOf(
            Entry("NLG_A.burst", directory = true, modified = old),
        ), start, ready = { Ready(null) }) { true }
        assertEquals(emptyList<Rescue>(), plan.rescue)
        assertEquals(listOf("NLG_A.burst"), plan.delete)
    }

    @Test
    fun withoutReadyTheFolderAndTheMergeLeftoverAreDeleted() {
        // Process death in the camera phase: frames may be half written
        val plan = Leftovers.plan(listOf(
            Entry("NLG_A.burst", directory = true, modified = old),
            Entry("NLG_A.dng", directory = false, modified = old),
        ), start, ready = { null }) { true }
        assertEquals(emptyList<Rescue>(), plan.rescue)
        assertEquals(listOf("NLG_A.burst", "NLG_A.dng"), plan.delete)
    }

    @Test
    fun finishedCaptureOnlyLeavesTheFolder() {
        // Recipe written, the folder not yet deleted: nothing to rescue, the DNG stays
        val asked = mutableListOf<String>()
        val plan = Leftovers.plan(listOf(
            Entry("NLG_A.burst", directory = true, modified = old),
            Entry("NLG_A.dng", directory = false, modified = old),
            Entry("NLG_A.json", directory = false, modified = old),
        ), start, ready = { asked += it; Ready("frame5.dng") }) { false }
        assertEquals(emptyList<String>(), asked)
        assertEquals(emptyList<Rescue>(), plan.rescue)
        assertEquals(listOf("NLG_A.burst"), plan.delete)
    }

    @Test
    fun keptPartialExposureIsNotRescuedTwice() {
        // Partial exposure saved in pending.json, the folder not yet deleted: no second photo from the release frame
        val plan = Leftovers.plan(listOf(
            Entry("NLG_A.burst", directory = true, modified = old),
            Entry("NLG_A_m1.exp", directory = false, modified = old),
            Entry("NLG_A_1.burst", directory = true, modified = old),  // other capture of the same millisecond
        ), start, ready = { Ready("frame0.dng") }) { true }
        assertEquals(listOf(Rescue("NLG_A_1.burst", "NLG_A_1.dng", "frame0.dng")), plan.rescue)
        assertEquals(listOf("NLG_A.burst"), plan.delete)
    }

    @Test
    fun captureOfThisProcessIsUntouched() {
        val asked = mutableListOf<String>()
        val plan = Leftovers.plan(listOf(
            Entry("NLG_A.burst", directory = true, modified = new),
        ), start, ready = { asked += it; Ready("frame0.dng") }) { true }
        assertEquals(emptyList<String>(), asked)
        assertEquals(emptyList<Rescue>(), plan.rescue)
        assertEquals(emptyList<String>(), plan.delete)
    }
}
