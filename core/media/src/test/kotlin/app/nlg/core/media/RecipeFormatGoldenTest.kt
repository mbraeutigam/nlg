package app.nlg.core.media

import app.nlg.core.presets.Adjustments
import app.nlg.core.presets.LookFile
import app.nlg.core.presets.RecipeV1
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Characterization of the recipe next to the DNG (JSON) and in the XMP: text in format 3 stays character-exact, fixed
 * example recipes are read field-exact, also those of format 1 (with and without format indication, migration via RecipeV1).
 * Key order in the comparison texts as in the JSON library of the unit tests (HashMap), not as on
 * Android.
 */
class RecipeFormatGoldenTest {
    /** settings.lens from format 1 with [n] values (i · 0.25) under the names of format 3. */
    private fun lens(n: Int, f: (Int) -> Float = { it * 0.25f }) =
        RecipeV1.LENS_ORDER.take(n).withIndex().associate { (i, name) -> RecipeV1.SETTING_NAMES.getValue(name) to f(i) }

    /** Full recipe; the lab value film-exposure.gamma does not go to the engine and stays as an unknown name. */
    private val full = Recipe(
        film = "cinemaday200", output = "cinema", filters = listOf("warm112", "pol"), aging = "dachboden20", cross = true,
        cctK = 3200.0, settings = mapOf("core.ev" to 0.5f, "core.strength" to 0.7f) + lens(12),
        adjustments = Adjustments(groups = mapOf("color" to "warm400"),
            modules = listOf("verlauf2-weich"), moduleValues = mapOf("graduated.angleDeg" to 12.5)),
        userPreset = "u-abc", file = RecipeFile("R3_2", "HIGH", "FULL", "SRGB", "JPEG"),
        location = Exif.Location(48.1, 11.5, 520.0, 1000L), capturedAt = "2026-11-21T12:00:00",
        camera = mapOf("id" to "0", "iso" to 100), developed = mapOf("jpeg" to "content://x", "cctK" to 5000.0),
        exposures = listOf(RecipeExposure("a.dng", ev = -1.0, dx = 0.1, mirror = true)), exposureEv = -0.5,
        zoom = RecipeZoom(2.0, 1.5), focus = RecipeFocus(0.4, 0.6, true, RecipeFocus.FACE),
        hdr = RecipeHdr("SERIES", 4, listOf(0.0, -2.0), -1.0), face = listOf(0.1, 0.2, 0.3, 0.4), viewMeter = 0.18,
        roll = "r-1", frame = 3, long = RecipeLong(2.0, 30, "TRAILS"),
        unknown = LookFile.Unknown(settings = mapOf("film-exposure.gamma" to 0.75)),
    )

    private val minimal = Recipe(film = "warm400", output = "neutral")

    @Test
    fun recipeFile() {
        assertEquals(FULL, full.toJson().toString())
        assertEquals(MINIMAL, minimal.toJson().toString())
        val r = Recipe.fromJson(JSONObject(FULL))
        assertEquals(full.copy(camera = r.camera, developed = r.developed), r)  // free maps: numbers come back as Int
        assertEquals(FULL, r.toJson().toString())
        assertEquals(minimal, Recipe.fromJson(JSONObject(MINIMAL)))
    }

    /** Format 1 migrates to format 3 and is written as format 3. */
    @Test
    fun oldRecipesMoveToVersionThree() {
        val r = Recipe.fromJson(JSONObject(OLD_FULL))
        assertEquals(full.copy(camera = r.camera, developed = r.developed, format = "nlg.recipe/1"), r)
        assertEquals(FULL, r.toJson().toString())
        assertEquals(minimal.copy(format = "nlg.recipe/1"), Recipe.fromJson(JSONObject(OLD_MINIMAL)))
        assertEquals(MINIMAL, Recipe.fromJson(JSONObject(OLD_MINIMAL)).toJson().toString())
        val x = Recipe.fromJson(JSONObject(OLD_FULL_XMP))
        assertEquals(FULL_XMP, Xmp.shareableRecipe(x))
    }

    @Test
    fun oldRecipeWithoutFormat() {
        val old = Recipe.fromJson(JSONObject(OLD))
        assertEquals(Recipe(film = "warm400", output = "print", filters = listOf("warm112"), cctK = null,
            settings = mapOf("core.ev" to 0.25f) + lens(12) { 0f }, capturedAt = "2025-01-01",
            format = Recipe.OLD_FORMAT), old)
        // Format 3 is stored
        assertEquals(Recipe.FORMAT, old.toJson().getString("format"))
    }

    @Test
    fun xmpRecipe() {
        assertEquals(FULL_XMP, Xmp.shareableRecipe(full))
    }

    private companion object {
        // Format 1 (before Plan 4a): legacy cases that migrate to format 3
        const val OLD = """{"film":"warm400","output":"print","filters":["warm112"],"aging":null,"cross":false,""" +
            """"cctK":null,"settings":{"ev":[0.25],"lens":[0,0,0,0,0,0,0,0,0,0,0,0]},"capturedAt":"2025-01-01"}"""
        const val OLD_FULL =
            """{"lensNamed":{"fringeHue":1.75,"fringeWidthUm":1,"lateralCa":0,"crossShadowHue":2,"crossHighHue":2.5,"crossHigh":2.75,"fringe":0.75,"vignetteShape":0.5,"fringeThresholdEv":1.25,"fringeMode":1.5,"crossShadow":2.25,"vignetteEv":0.25},"roll":"r-1","focus":{"x":0.4,"y":0.6,"source":"face","locked":true},"developed":{"jpeg":"content:\/\/x","cctK":5000},"long":{"duration":2,"mode":"TRAILS","frames":30},"output":"cinema","exposureEv":-0.5,"file":{"colorSpace":"SRGB","aspect":"R3_2","compression":"HIGH","resolution":"FULL","fileFormat":"JPEG"},"cctK":3200,"camera":{"iso":100,"id":"0"},"viewMeter":0.18,"settings":{"ev":[0.5],"strength":[0.699999988079071],"lens":[0,0.25,0.5,0.75,1,1.25,1.5,1.75,2,2.25,2.5,2.75]},"format":"nlg.recipe\/1","cross":true,"zoom":{"crop":1.5,"ratio":2},"film":"cinemaday200","filters":["warm112","pol"],"userPreset":"u-abc","exposures":[{"ev":-1,"mirror":true,"file":"a.dng","dx":0.1,"source":"camera"}],"face":[0.1,0.2,0.3,0.4],"adjust":{"values":{"film-exposure.gamma":0.75},"groups":{"color":"warm400"},"moduleValues":{"graduated.angleDeg":12.5},"modules":["verlauf2-weich"]},"hdr":{"minGhost":1,"evs":[0,-2],"method":"SERIES","frames":4,"nEff":1,"underEv":-1,"baselineEv":0},"capturedAt":"2026-11-21T12:00:00","location":{"alt":520,"lon":11.5,"lat":48.1,"timeMs":1000},"aging":"dachboden20","frame":3}"""
        const val OLD_MINIMAL =
            """{"output":"neutral","settings":{},"format":"nlg.recipe\/1","cross":false,"cctK":null,"capturedAt":"","film":"warm400","filters":[],"aging":null,"camera":{},"developed":{},"userPreset":null}"""
        const val OLD_FULL_XMP =
            """{"settings":{"ev":[0.5],"strength":[0.699999988079071],"lens":[0,0.25,0.5,0.75,1,1.25,1.5,1.75,2,2.25,2.5,2.75]},"lensNamed":{"fringeHue":1.75,"fringeWidthUm":1,"lateralCa":0,"crossShadowHue":2,"crossHighHue":2.5,"crossHigh":2.75,"fringe":0.75,"vignetteShape":0.5,"fringeThresholdEv":1.25,"fringeMode":1.5,"crossShadow":2.25,"vignetteEv":0.25},"format":"nlg.recipe\/1","cross":true,"roll":"r-1","focus":{"x":0.4,"y":0.6,"source":"face","locked":true},"zoom":{"crop":1.5,"ratio":2},"film":"cinemaday200","filters":["warm112","pol"],"developed":{},"long":{"duration":2,"mode":"TRAILS","frames":30},"userPreset":"u-abc","output":"cinema","exposureEv":-0.5,"face":[0.1,0.2,0.3,0.4],"file":{"colorSpace":"SRGB","aspect":"R3_2","compression":"HIGH","resolution":"FULL","fileFormat":"JPEG"},"adjust":{"values":{"film-exposure.gamma":0.75},"groups":{"color":"warm400"},"moduleValues":{"graduated.angleDeg":12.5},"modules":["verlauf2-weich"]},"hdr":{"minGhost":1,"evs":[0,-2],"method":"SERIES","frames":4,"nEff":1,"underEv":-1,"baselineEv":0},"cctK":3200,"capturedAt":"2026-11-21T12:00:00","aging":"dachboden20","camera":{"iso":100,"id":"0"},"viewMeter":0.18,"frame":3}"""
        // Format 3
        const val FULL =
            """{"settings":{"core.strength":0.699999988079071,"crossover.shadow":2.25,"core.ev":0.5,"graduated.angle_deg":12.5,"vignette.ev":0.25,"crossover.high_hue":2.5,"crossover.shadow_hue":2,"fringe.width_um":1,"crossover.high":2.75,"fringe.strength":0.75,"fringe.hue":1.75,"fringe.threshold_ev":1.25,"vignette.shape":0.5,"core.film_aging":"dachboden20","core.filters":["warm112","pol"],"core.cross_process":true,"lateral_ca.strength":0,"film-exposure.gamma":0.75,"fringe.mode":1.5},"format":"nlg.recipe\/3","roll":"r-1","groups":{"color":"warm400"},"focus":{"x":0.4,"y":0.6,"source":"face","locked":true},"zoom":{"crop":1.5,"ratio":2},"film":"cinemaday200","variants":{"graduated":"verlauf2-weich"},"developed":{"jpeg":"content:\/\/x","cctK":5000},"modules":["graduated"],"long":{"duration":2,"mode":"TRAILS","frames":30},"userPreset":"u-abc","output":"cinema","exposures":[{"ev":-1,"mirror":true,"file":"a.dng","dx":0.1,"source":"camera"}],"exposureEv":-0.5,"face":[0.1,0.2,0.3,0.4],"file":{"colorSpace":"SRGB","aspect":"R3_2","compression":"HIGH","resolution":"FULL","fileFormat":"JPEG"},"hdr":{"minGhost":1,"evs":[0,-2],"method":"SERIES","frames":4,"nEff":1,"underEv":-1,"baselineEv":0},"cctK":3200,"capturedAt":"2026-11-21T12:00:00","location":{"alt":520,"lon":11.5,"lat":48.1,"timeMs":1000},"camera":{"iso":100,"id":"0"},"viewMeter":0.18,"frame":3}"""
        const val MINIMAL =
            """{"output":"neutral","settings":{},"format":"nlg.recipe\/3","cctK":null,"groups":{},"capturedAt":"","film":"warm400","variants":{},"camera":{},"developed":{},"modules":[],"userPreset":null}"""
        const val FULL_XMP =
            """{"settings":{"core.strength":0.699999988079071,"crossover.shadow":2.25,"core.ev":0.5,"graduated.angle_deg":12.5,"vignette.ev":0.25,"crossover.high_hue":2.5,"crossover.shadow_hue":2,"fringe.width_um":1,"crossover.high":2.75,"fringe.strength":0.75,"fringe.hue":1.75,"fringe.threshold_ev":1.25,"vignette.shape":0.5,"core.film_aging":"dachboden20","core.filters":["warm112","pol"],"core.cross_process":true,"lateral_ca.strength":0,"film-exposure.gamma":0.75,"fringe.mode":1.5},"format":"nlg.recipe\/3","roll":"r-1","groups":{"color":"warm400"},"focus":{"x":0.4,"y":0.6,"source":"face","locked":true},"zoom":{"crop":1.5,"ratio":2},"film":"cinemaday200","variants":{"graduated":"verlauf2-weich"},"developed":{},"modules":["graduated"],"long":{"duration":2,"mode":"TRAILS","frames":30},"userPreset":"u-abc","output":"cinema","exposureEv":-0.5,"face":[0.1,0.2,0.3,0.4],"file":{"colorSpace":"SRGB","aspect":"R3_2","compression":"HIGH","resolution":"FULL","fileFormat":"JPEG"},"hdr":{"minGhost":1,"evs":[0,-2],"method":"SERIES","frames":4,"nEff":1,"underEv":-1,"baselineEv":0},"cctK":3200,"capturedAt":"2026-11-21T12:00:00","camera":{"iso":100,"id":"0"},"viewMeter":0.18,"frame":3}"""
    }
}
