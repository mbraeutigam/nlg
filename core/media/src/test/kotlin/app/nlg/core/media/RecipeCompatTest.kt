package app.nlg.core.media

import app.nlg.core.engine.RecipeSettings
import app.nlg.core.engine.Viewfinder
import app.nlg.core.presets.Adjustments
import app.nlg.core.presets.LookFile
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Backward compatibility of the recipes (docs/09 §2): format 1 migrates to format 3, newer formats keep everything. */
class RecipeCompatTest {
    private val lens = Viewfinder.FilmSettings(lateralCa = 12f, lateralCaType = 2f, lateralCaProfile = 0.5f)

    private fun old(settings: String) = Recipe.fromJson(JSONObject(
        """{"format":"nlg.recipe/1","film":"warm400","output":"neutral","settings":$settings}"""))

    private fun roundTrip(r: Recipe) = Recipe.fromJson(JSONObject(r.toJson().toString()))

    /** All legacy files from task 1 (recipes and XMP recipe) read, write format 3 and read the same. */
    @Test
    fun oldRecipesMigrate() {
        val dir = File(System.getProperty("user.dir"), "src/test/resources/look_v1")
        val files = dir.listFiles { f -> f.name.startsWith("recipe_") || f.name.startsWith("xmp_") }.orEmpty()
        assertEquals(19, files.size)
        for (f in files) {
            val r = Recipe.fromJson(JSONObject(f.readText()))
            val o = r.toJson()
            assertEquals(f.name, Recipe.FORMAT, o.getString("format"))
            for (k in listOf("adjust", "lensNamed", "filters", "aging", "cross")) assertFalse("${f.name} $k", o.has(k))
            val back = Recipe.fromJson(JSONObject(o.toString()))
            // extra holds JSONObject/JSONArray (without equals): compare as text
            assertEquals(f.name, r.copy(format = Recipe.FORMAT, extra = emptyMap()), back.copy(extra = emptyMap()))
            assertEquals(f.name, JSONObject(r.extra).toString(), JSONObject(back.extra).toString())
        }
    }

    @Test
    fun ownRecipesAreVersionThree() {
        val r = Recipe(film = "warm400", output = "neutral", settings = RecipeSettings.toNamed(lens))
        val o = r.toJson()
        assertEquals("nlg.recipe/3", o.getString("format"))
        assertEquals(12.0, o.getJSONObject("settings").getDouble("lateral_ca.strength"), 0.0)
        assertEquals(2.0, o.getJSONObject("settings").getDouble("lateral_ca.type"), 0.0)
        val back = roundTrip(r)
        assertFalse(back.isNewerFormat)
        assertTrue(back.extra.isEmpty())
        assertEquals(r, back)
        assertEquals(1, Recipe.formatMajor(null))
        assertEquals(3, Recipe.formatMajor("nlg.recipe/3.1"))
    }

    @Test
    fun futureRecipeKeepsKnownValuesAndUnknownFields() {
        // Imagined recipe version 4: unknown names, modules and fields on top
        val o = Recipe(film = "warm400", output = "neutral", settings = RecipeSettings.toNamed(lens),
            adjustments = Adjustments(modules = listOf("verlauf2-weich"))).toJson()
        o.put("format", "nlg.recipe/4")
        o.getJSONObject("settings").put("new_module.amount", 0.3).put("lateral_ca.new_knob", JSONArray().put(1).put(2))
        o.getJSONArray("modules").put("new_module")
        o.getJSONObject("variants").put("new_module", "neu-1")
        o.put("future", JSONObject().put("a", 1))

        val r = Recipe.fromJson(o)
        assertTrue(r.isNewerFormat)
        val s = RecipeSettings.fromNamed(r.settings)
        assertEquals(12f, s.lateralCa, 1e-6f)
        assertEquals(2f, s.lateralCaType, 1e-6f)
        assertEquals(listOf("verlauf2-weich"), r.adjustments.modules)
        assertEquals(setOf("new_module.amount", "lateral_ca.new_knob"), r.unknown.settings.keys)
        assertEquals(listOf("new_module"), r.unknown.modules)

        // Save again: nothing is lost, version stays
        val back = JSONObject(r.copy(developed = mapOf("jpeg" to "content://x")).toJson().toString())
        assertEquals("nlg.recipe/4", back.getString("format"))
        assertEquals(1, back.getJSONObject("future").getInt("a"))
        assertEquals(0.3, back.getJSONObject("settings").getDouble("new_module.amount"), 1e-9)
        assertEquals(2, back.getJSONObject("settings").getJSONArray("lateral_ca.new_knob").length())
        assertEquals(listOf("graduated", "new_module"), back.getJSONArray("modules").let { a -> List(a.length()) { a.getString(it) } })
        assertEquals("neu-1", back.getJSONObject("variants").getString("new_module"))
    }

    /** read → write → read: the same, also with unknown content in a format 3 recipe. */
    @Test
    fun rewriteKeepsUnknown() {
        val o = Recipe(film = "warm400", output = "neutral", settings = RecipeSettings.toNamed(lens),
            adjustments = Adjustments(modules = listOf("verlauf2-weich"), moduleValues = mapOf("graduated.angleDeg" to 20.0)))
            .toJson()
        o.getJSONObject("settings").put("zukunft.wert", JSONObject().put("x", 1)).put("zukunft.text", "a")
        o.getJSONArray("modules").put(0, "vorher_modul").put("graduated")
        o.getJSONObject("variants").put("vorher_modul", JSONObject.NULL)
        o.put("oben", JSONArray().put("x"))
        val r = Recipe.fromJson(o)
        val again = Recipe.fromJson(JSONObject(r.toJson().toString()))
        assertEquals(r, again)
        assertEquals(LookFile.Unknown(settings = mapOf("zukunft.wert" to mapOf("x" to 1.0), "zukunft.text" to "a"),
            modules = listOf("vorher_modul"), variants = mapOf("vorher_modul" to null), modulesAt = listOf(0)), again.unknown)
        assertEquals(r.toJson().toString(), again.toJson().toString())
    }

    /** Recipe fields outside the look survive reading and writing (carry-over from task 1). */
    @Test
    fun recipeFieldsRoundTrip() {
        val r = Recipe(film = "warm400", output = "neutral",
            exposures = listOf(RecipeExposure("a.dng", ev = -1.0, dx = 0.1, dy = -0.2, rotDeg = 90.0, mirror = true,
                shutterS = 0.5, source = RecipeExposure.GALLERY), RecipeExposure("b.dng")),
            exposureEv = -0.5, zoom = RecipeZoom(2.0, 1.5), focus = RecipeFocus(0.4, 0.6, true, RecipeFocus.EYE),
            hdr = RecipeHdr("BRACKET", 3, listOf(0.0, -2.0, 2.0), -1.0, 2.5, 0.3, 0.7), face = listOf(0.1, 0.2, 0.3, 0.4),
            viewMeter = 0.18, roll = "r-1", frame = 3, long = RecipeLong(2.0, 30, "TRAILS"),
            location = Exif.Location(48.1, 11.5, 520.0, 1000L))
        assertEquals(r, roundTrip(r))
        val bare = Recipe(film = "warm400", output = "neutral")
        assertEquals(bare, roundTrip(bare))
        // Without height
        val noAlt = bare.copy(location = Exif.Location(48.1, 11.5, null, 5L))
        assertEquals(noAlt, roundTrip(noAlt))
        if (app.nlg.core.engine.EngineFeatures.BOKEH) {
            val b = bare.copy(bokeh = RecipeBokeh("klar", 2.8, 0.3, 0.7, 90.0, 0.25))
            assertEquals(b, roundTrip(b))
        }
    }

    @Test
    fun olderShortLensArraysStillWork() {
        val twelve = "[5,0,0,0,0,0,0,0,0,0,0,0]"
        val s = RecipeSettings.fromNamed(old("""{"lens":$twelve}""").settings)
        assertEquals(5f, s.lateralCa, 1e-6f)
        assertEquals(Viewfinder.FilmSettings().lateralCaType, s.lateralCaType, 0f)
    }

    @Test
    fun bloomIsOptional() {
        // Recipes before the bloom (29 lens values): off
        val before = JSONArray(List(29) { if (it == 0) 5 else 0 })
        assertEquals(0f, RecipeSettings.fromNamed(old("""{"lens":$before}""").settings).bloom, 0f)
        // New recipes: value is kept and appears named in the recipe
        val o = Recipe(film = "warm400", output = "neutral",
            settings = RecipeSettings.toNamed(Viewfinder.FilmSettings(bloom = 1.5f))).toJson()
        assertEquals(1.5, o.getJSONObject("settings").getDouble("scene_optics.bloom"), 1e-6)
        assertEquals(1.5f, RecipeSettings.fromNamed(Recipe.fromJson(o).settings).bloom, 1e-6f)
    }

    @Test
    fun bloomTintIsOptional() {
        // Recipes before the bloom tint (38 lens values): tint off, hue warm orange
        val before = JSONArray(List(38) { if (it == 29) 1 else 0 })
        val o1 = RecipeSettings.fromNamed(old("""{"lens":$before}""").settings)
        assertEquals(1f, o1.bloom, 0f)
        assertEquals(0f, o1.bloomTint, 0f)
        assertEquals(30f, o1.bloomTintHue, 0f)
        assertEquals(0f, o1.bloomNeutral, 0f)
        // New recipes: values are kept and appear named in the recipe
        val o = Recipe(film = "warm400", output = "neutral",
            settings = RecipeSettings.toNamed(Viewfinder.FilmSettings(bloom = 1f, bloomTint = 0.4f, bloomTintHue = 200f))).toJson()
        assertEquals(0.4, o.getJSONObject("settings").getDouble("scene_optics.bloom_tint"), 1e-6)
        val back = RecipeSettings.fromNamed(Recipe.fromJson(o).settings)
        assertEquals(0.4f, back.bloomTint, 1e-6f)
        assertEquals(200f, back.bloomTintHue, 1e-6f)
    }
}
