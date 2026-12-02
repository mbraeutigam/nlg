package app.nlg.core.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FpsChoiceTest {
    private val pixelLike = listOf(15 to 15, 7 to 30, 15 to 30, 30 to 30, 24 to 24)

    @Test fun picksFixedThirty() = assertEquals(30 to 30, FpsChoice.choose(pixelLike, 30))
    @Test fun picksFixedFifteenWhenIdle() = assertEquals(15 to 15, FpsChoice.choose(pixelLike, 15))
    @Test fun fallsBackToSmallest() = assertEquals(15 to 30, FpsChoice.choose(listOf(15 to 30, 30 to 30), 10))
    @Test fun emptyGivesNull() = assertNull(FpsChoice.choose(emptyList(), 30))

    // Pixel front camera: dark, ISO 1231 at the analog maximum 1230, time 1/30 s at 30 fps
    private val front = listOf(15 to 15, 15 to 24, 24 to 24, 15 to 30, 24 to 30, 30 to 30)

    @Test fun darkPicksVariableRange() = assertEquals(15 to 30, FpsChoice.choose(front, 30, dark = true))
    @Test fun darkIdleStaysFixedFifteen() = assertEquals(15 to 15, FpsChoice.choose(front, 15, dark = true))

    @Test fun darkNeedsFullFrameAndAnalogMaximum() {
        assertTrue(FpsChoice.dark(false, 32_915_340, 1231, 1230, 30))
        assertFalse(FpsChoice.dark(false, 32_915_340, 800, 1230, 30))   // ISO still below the maximum
        assertFalse(FpsChoice.dark(false, 20_000_000, 1231, 1230, 30))  // time still below one frame duration
    }

    @Test fun darkHasAGap() {
        assertTrue(FpsChoice.dark(true, 25_000_000, 1231, 1230, 30))    // somewhat brighter: stays dark (hysteresis)
        assertFalse(FpsChoice.dark(true, 15_000_000, 1231, 1230, 30))   // below half the frame duration: off
        assertFalse(FpsChoice.dark(true, 60_000_000, 500, 1230, 30))    // ISO below half the maximum: off
        assertTrue(FpsChoice.dark(true, 0, 0, 1230, 30))                // without values: unchanged
    }
}
