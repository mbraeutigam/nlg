package app.nlg.core.media

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RecipeExposureTest {
    @Test fun oldRecipesWithFileNamesStayReadable() {
        val old = JSONObject("""{"film":"orange400","output":"neutral","exposures":["NLG_1_m1.exp"]}""")
        val r = Recipe.fromJson(old)
        assertEquals(listOf(RecipeExposure("NLG_1_m1.exp")), r.exposures)
        assertNull(r.exposureEv)
    }

    @Test fun weightedExposuresRoundTrip() {
        val parts = listOf(RecipeExposure("a.exp", ev = -1.5, dx = 0.04, dy = -0.02, rotDeg = 3.5, mirror = true,
            shutterS = 0.0167, source = RecipeExposure.GALLERY))
        val r = Recipe(film = "orange400", output = "neutral", exposures = parts, exposureEv = -0.5)
        val back = Recipe.fromJson(JSONObject(r.toJson().toString()))
        assertEquals(parts, back.exposures)
        assertEquals(-0.5, back.exposureEv!!, 1e-9)
    }
}
