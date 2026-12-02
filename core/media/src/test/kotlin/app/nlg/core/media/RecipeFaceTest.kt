package app.nlg.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Face as the development's metering region (docs/22): stored in the recipe, converted for the zoom onto the raw. */
class RecipeFaceTest {
    private val base = Recipe(film = "warm400", output = "scan")

    @Test
    fun faceRoundTripAndOlderRecipesHaveNone() {
        val r = base.copy(face = listOf(0.2, 0.3, 0.45, 0.6))
        assertEquals(r.face, Recipe.fromJson(org.json.JSONObject(r.toJson().toString())).face)
        assertNull(Recipe.fromJson(org.json.JSONObject(base.toJson().toString())).face)
    }

    @Test
    fun regionWithoutZoomIsTheFace() {
        assertEquals(listOf(0.2, 0.3, 0.45, 0.6), meterRegion(base.copy(face = listOf(0.2, 0.3, 0.45, 0.6))))
        assertNull(meterRegion(base))
        assertNull(meterRegion(base.copy(face = listOf(0.5, 0.5, 0.5, 0.7))))  // empty
    }

    @Test
    fun zoomMovesTheFaceTowardsTheMiddleOfTheRaw() {
        // With crop 2 the viewfinder shows the middle half of the raw: viewfinder edge 0 → raw 0.25, viewfinder edge 1 → 0.75
        val r = meterRegion(base.copy(face = listOf(0.0, 0.5, 1.0, 0.7), zoom = RecipeZoom(2.0, 2.0)))!!
        val expected = listOf(0.25, 0.5, 0.75, 0.6)
        for (i in 0 until 4) assertEquals(expected[i], r[i], 1e-12)
    }

    @Test
    fun viewMeterLimitOnlyWithoutTapAndFace() {  // docs/22 §4.1
        assertTrue(viewMeterLimit(base))
        assertTrue(viewMeterLimit(base.copy(focus = RecipeFocus(0.5, 0.5, false, RecipeFocus.CENTER))))
        assertFalse(viewMeterLimit(base.copy(focus = RecipeFocus(0.3, 0.6, true, RecipeFocus.TAP))))
        assertFalse(viewMeterLimit(base.copy(focus = RecipeFocus(0.3, 0.6, false, RecipeFocus.EYE))))
        assertFalse(viewMeterLimit(base.copy(face = listOf(0.2, 0.3, 0.45, 0.6))))
    }
}
