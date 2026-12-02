package app.nlg.core.camera

import org.junit.Assert.assertEquals
import org.junit.Test

/** Experience-based lower bound of the HDR underexposure (UnderFloor, docs/16 §4.2). */
class UnderFloorTest {
    @Test
    fun aLoweringThatClipsAgainSetsTheFloor() {
        val f = UnderFloor()
        f.changed(3.0, 2.0, 0)
        f.changed(2.0, 1.0, 1_000)
        f.changed(1.0, 0.0, 2_000)
        assertEquals(0.0, f.apply(0.0, 2_500, false), 0.0)
        f.changed(0.0, 3.0, 3_500)  // lamp clips
        assertEquals(1.0, f.floor, 0.0)
        assertEquals(1.0, f.apply(0.0, 20_000, false), 0.0)
        assertEquals(3.0, f.apply(3.0, 20_000, false), 0.0)
    }

    @Test
    fun aLateRaiseIsANewSceneAndSetsNoFloor() {
        val f = UnderFloor()
        f.changed(1.0, 0.0, 0)
        f.changed(0.0, 3.0, UnderFloor.FAIL_MS)
        assertEquals(0.0, f.apply(0.0, UnderFloor.FAIL_MS, false), 0.0)
    }

    @Test
    fun theFloorEndsWithMovementOrAfterTheHoldTime() {
        val f = UnderFloor()
        f.changed(1.0, 0.0, 0)
        f.changed(0.0, 3.0, 1_000)
        assertEquals(0.0, f.apply(0.0, 2_000, true), 0.0)
        f.changed(1.0, 0.0, 3_000)
        f.changed(0.0, 3.0, 4_000)
        assertEquals(1.0, f.apply(0.0, 4_000 + UnderFloor.HOLD_MS - 1, false), 0.0)
        assertEquals(0.0, f.apply(0.0, 4_000 + UnderFloor.HOLD_MS, false), 0.0)
    }
}
