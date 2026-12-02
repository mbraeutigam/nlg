package app.nlg.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Read and write a recipe with zoom and focus (docs/14 §5). */
class RecipeZoomTest {
    @Test
    fun zoomAndFocusRoundTrip() {
        val r = Recipe(film = "warm400", output = "scan", zoom = RecipeZoom(2.6, 2.6), focus = RecipeFocus(0.25, 0.75, true))
        val back = Recipe.fromJson(org.json.JSONObject(r.toJson().toString()))
        assertEquals(RecipeZoom(2.6, 2.6), back.zoom)
        assertEquals(RecipeFocus(0.25, 0.75, true), back.focus)
    }

    @Test
    fun focusSourceRoundTripAndOlderRecipesCountAsTap() {
        val face = Recipe(film = "warm400", output = "scan", focus = RecipeFocus(0.6, 0.4, false, RecipeFocus.FACE))
        assertEquals(face.focus, Recipe.fromJson(org.json.JSONObject(face.toJson().toString())).focus)
        // Recipe before docs/18: focus without origin
        val old = org.json.JSONObject(face.toJson().toString()).apply { getJSONObject("focus").remove("source") }
        assertEquals(RecipeFocus.TAP, Recipe.fromJson(old).focus!!.source)
    }

    @Test
    fun hdrRoundTrip() {
        val h = RecipeHdr("SERIES_HIGHLIGHTS", 7, listOf(-2.0, -4.0), 0.0, 5.2, 0.4, 1.2)
        val back = Recipe.fromJson(org.json.JSONObject(Recipe(film = "warm400", output = "scan", hdr = h).toJson().toString()))
        assertEquals(h, back.hdr)
    }

    @Test
    fun olderRecipesHaveNoZoom() {
        val back = Recipe.fromJson(org.json.JSONObject(Recipe(film = "warm400", output = "scan").toJson().toString()))
        assertNull(back.zoom)
        assertNull(back.focus)
        assertNull(back.hdr)
    }
}
