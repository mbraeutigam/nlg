package app.nlg.core.media

import app.nlg.core.engine.with
import app.nlg.core.engine.Viewfinder
import app.nlg.core.presets.Adjustments
import app.nlg.core.presets.PluginSchema
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Values per the schema, origin and status "Original" (docs/12 M5). */
class LookValuesTest {
    private val schema = PluginSchema.parse(JSONObject(File("../presets/src/main/assets/packs/schema.json").readText()))

    @Test
    fun liveValuesMapToEngineSettings() {
        val s = Viewfinder.FilmSettings()
        val grain = schema.param("grain.strength")!!.device as PluginSchema.Device.Live
        // relative: display = preset × factor
        val t = LookValues.withLive(s, grain, 1.5f, preset = 0.5f)
        assertEquals(3f, t.grain, 1e-6f)
        assertEquals(1.5f, LookValues.live(t, grain, 0.5f), 1e-6f)
        val m = schema.param("scan.filtration.m")!!.device as PluginSchema.Device.Live
        val u = LookValues.withLive(s, m, 12f, 0f)
        assertEquals(listOf(0f, 12f, 0f), u.filtrationCc)
        val pts = schema.param("print.printerPoints.blue")!!.device as PluginSchema.Device.Live
        assertEquals(listOf(0f, 0f, -3f), LookValues.withLive(s, pts, -3f, 0f).printerPoints)
    }

    @Test
    fun originalOnlyWithUnchangedFilmPreset() {
        val d = Viewfinder.FilmSettings(brightnessEv = 0.3f)
        assertTrue(LookValues.isOriginal(d, d, Adjustments()))
        // Lab work (exposure, brightness, filtration, printing light) stays Original (09 §4.4)
        assertTrue(LookValues.isOriginal(d.copy(ev = 1f, brightnessEv = -1f, filtrationCc = listOf(5f, 0f, 0f),
            printerPoints = listOf(1f, 2f, 3f)), d, Adjustments()))
        assertFalse(LookValues.isOriginal(d.copy(push = 1f), d, Adjustments()))
        assertFalse(LookValues.isOriginal(d.copy(grain = 1.2f), d, Adjustments()))
        assertFalse(LookValues.isOriginal(d, d, Adjustments(groups = mapOf("grain" to "bwneutral400"))))
        assertFalse(LookValues.isOriginal(d, d, Adjustments(values = mapOf("halation.radiusUm" to 200.0))))
    }

    @Test
    fun originOfValues() {
        assertEquals(LookValues.Origin.PRESET, LookValues.origin(1.0, 1.0, null))
        assertEquals(LookValues.Origin.USER_PRESET, LookValues.origin(2f, 1.0, 2.0))
        assertEquals(LookValues.Origin.CHANGED, LookValues.origin(3f, 1.0, 2.0))
        assertEquals(LookValues.Origin.PRESET, LookValues.origin(true, true, false))
    }

    @Test
    fun takenGroupBringsDonorValues() {
        val film = mapOf("grain.strength" to 1.0, "grain.monochrome" to false, "halation.radiusUm" to 120.0)
        val donor = mapOf("grain.strength" to 0.8, "grain.monochrome" to true, "grain.sizeFactor" to 1.2,
            "halation.radiusUm" to 300.0)
        val eff = LookValues.effectiveFilmValues(film, Adjustments(groups = mapOf("grain" to "bwneutral400")), schema) { donor }
        assertEquals(0.8, eff["grain.strength"])
        assertEquals(true, eff["grain.monochrome"])
        assertEquals(1.2, eff["grain.sizeFactor"])
        assertEquals(120.0, eff["halation.radiusUm"])  // other groups stay
    }

    @Test
    fun recipeKeepsAdjustmentsAndUserPreset() {
        val r = Recipe(film = "warm400", output = "neutral", settings = mapOf("core.push" to 1f),
            adjustments = Adjustments(mapOf("halation" to "cinemanight400"), mapOf("grain.sizeFactor" to 1.5)),
            userPreset = "u-1234abcd")
        val back = Recipe.fromJson(JSONObject(r.toJson().toString()))
        assertEquals(r.adjustments, back.adjustments)
        assertEquals("u-1234abcd", back.userPreset)
        // older recipes without adjustments
        val old = Recipe.fromJson(JSONObject("""{"film":"warm400","output":"neutral","userPreset":null}"""))
        assertTrue(old.adjustments.isEmpty)
        assertEquals(null, old.userPreset)
    }

    /** An effect or a front filter ends "Original" (docs/51 §9); the value of the film itself does not. */
    @Test
    fun originalOnlyWithoutEffects() {
        val d = Viewfinder.FilmSettings(bloom = 0.1f)
        assertFalse(LookValues.isOriginal(d.with("projector.amount", 1f), d, Adjustments()))
        assertFalse(LookValues.isOriginal(d.copy(vignetteEv = 1f), d, Adjustments()))
        assertFalse(LookValues.isOriginal(d, d, Adjustments(), filter = "gelb"))
        assertFalse(LookValues.isOriginal(d, d, Adjustments(), aging = "zimmer10"))
    }
}
