package app.nlg.core.media

import app.nlg.core.engine.RecipeSettings
import app.nlg.core.engine.Viewfinder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** Strength of the preset (docs/27 §5): in the recipe, old recipes without strength, short form. */
class StrengthTest {
    @Test
    fun recipeRoundTrip() {
        val s = Viewfinder.FilmSettings(strength = 0.7f)
        assertEquals(0.7f, RecipeSettings.fromNamed(RecipeSettings.toNamed(s)).strength, 1e-6f)
        val r = Recipe(film = "warm400", output = "neutral", settings = RecipeSettings.toNamed(s))
        assertEquals(0.7f, Recipe.fromJson(org.json.JSONObject(r.toJson().toString())).settings["core.strength"])
    }

    @Test
    fun oldRecipesAreFullStrength() {
        fun old(settings: String) = Recipe.fromJson(org.json.JSONObject(
            """{"format":"nlg.recipe/1","film":"warm400","output":"neutral","settings":$settings}"""))
        assertEquals(1f, RecipeSettings.fromNamed(old("""{"ev":[0.3]}""").settings).strength, 0f)
        assertEquals(2f, old("""{"strength":[3]}""").settings["core.strength"])  // limited to 200 %
        assertEquals(2f, RecipeSettings.fromNamed(mapOf("core.strength" to 3f)).strength, 0f)
    }

    @Test
    fun summaryShowsStrengthBelowFull() {
        val names = Xmp.Names(film = "Warm 400", output = "Neutral-Scan")
        val weak = Recipe(film = "warm400", output = "neutral", settings = mapOf("core.strength" to 0.7f))
        assertEquals("Warm 400 · 70 % · Neutral-Scan", Xmp.summary(weak, names, locale = Locale.GERMANY))
        val full = Recipe(film = "warm400", output = "neutral", settings = mapOf("core.strength" to 1f))
        assertTrue("%" !in Xmp.summary(full, names, locale = Locale.GERMANY))
        val strong = Recipe(film = "warm400", output = "neutral", settings = mapOf("core.strength" to 1.5f))
        assertEquals("Warm 400 · 150 % · Neutral-Scan", Xmp.summary(strong, names, locale = Locale.GERMANY))
    }

    @Test
    fun lensModulesRoundTrip() {  // docs/33 N1
        val s = Viewfinder.FilmSettings(lateralCa = 6f, vignetteEv = 0.7f, fringe = 0.5f, fringeMode = 1f, fringeHue = 200f,
            crossShadow = 0.3f, crossShadowHue = 90f, crossHigh = 0.2f)
        val r = Recipe(film = "warm400", output = "neutral", settings = RecipeSettings.toNamed(s))
        val back = RecipeSettings.fromNamed(Recipe.fromJson(org.json.JSONObject(r.toJson().toString())).settings)
        assertEquals(RecipeSettings.modules(s), RecipeSettings.modules(back))
        assertEquals(RecipeSettings.modules(Viewfinder.FilmSettings()),
            RecipeSettings.modules(RecipeSettings.fromNamed(mapOf("core.ev" to 0f))))
    }
}
