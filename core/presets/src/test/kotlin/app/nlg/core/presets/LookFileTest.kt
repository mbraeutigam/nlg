package app.nlg.core.presets

import app.nlg.core.engine.FilmSettingFields
import app.nlg.core.engine.RecipeSettings
import app.nlg.core.engine.Viewfinder.FilmSettings
import app.nlg.core.presets.gen.ModuleCatalog
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Look in format 3 ([LookFile]): flat map with names, modules with variants, unknown things are preserved. */
class LookFileTest {
    private fun JSONArray.strings() = List(length()) { getString(it) }

    private fun roundTrip(v: LookFile.Values): LookFile.Values = LookFile.read(JSONObject().also { LookFile.write(it, v) })

    @Test
    fun unknownNamesAndModulesSurvive() {
        val o = JSONObject("""{"settings":{"core.ev":0.5,"zukunft.regler":1.5,"zukunft.liste":[1,"a",{"b":null}],
            "zukunft.text":"x","zukunft.leer":null},
            "modules":["zukunft","graduated","dodge","light_leak","noch_eins"],
            "variants":{"graduated":"verlauf2-weich","zukunft":"z1","dodge":"neu","light_leak":"balgen","waise":"w"}}""")
        val v = LookFile.read(o)
        assertEquals(mapOf("core.ev" to 0.5f), v.live)
        assertEquals(listOf("verlauf2-weich", "balgen"), v.adjustments.modules)
        assertEquals(listOf("zukunft", "dodge", "noch_eins"), v.unknown.modules)
        assertEquals(mapOf("zukunft" to "z1", "dodge" to "neu", "waise" to "w"), v.unknown.variants)
        assertEquals(mapOf("zukunft.regler" to 1.5, "zukunft.liste" to listOf(1.0, "a", mapOf("b" to null)),
            "zukunft.text" to "x", "zukunft.leer" to null), v.unknown.settings)

        val w = JSONObject().also { LookFile.write(it, v) }
        assertEquals(listOf("zukunft", "graduated", "dodge", "light_leak", "noch_eins"), w.getJSONArray("modules").strings())
        val vars = w.getJSONObject("variants")
        assertEquals(5, vars.length())
        assertEquals("verlauf2-weich", vars.getString("graduated"))
        assertEquals("neu", vars.getString("dodge"))
        assertEquals("w", vars.getString("waise"))
        val s = w.getJSONObject("settings")
        assertEquals(1.5, s.getDouble("zukunft.regler"), 0.0)
        assertTrue(s.isNull("zukunft.leer") && s.has("zukunft.leer"))
        assertEquals(v, LookFile.read(w))

        // Without known modules the unknown ones stay in their order; a new module comes after the old positions
        val more = v.copy(adjustments = v.adjustments.copy(modules = listOf("verlauf2-weich", "balgen", "selen")))
        assertEquals(listOf("zukunft", "graduated", "dodge", "light_leak", "noch_eins", "toning"),
            JSONObject().also { LookFile.write(it, more) }.getJSONArray("modules").strings())
        val fewer = v.copy(adjustments = v.adjustments.copy(modules = emptyList()))
        assertEquals(listOf("zukunft", "dodge", "noch_eins"),
            JSONObject().also { LookFile.write(it, fewer) }.getJSONArray("modules").strings())
    }

    @Test
    fun missingNamesAreDefaults() {
        val v = LookFile.read(JSONObject("""{"settings":{}}"""))
        assertEquals(LookFile.Values(emptyMap(), Adjustments(), LookFile.CoreFields(), LookFile.Unknown()), v)
        assertEquals(LookFile.Values(emptyMap(), Adjustments(), LookFile.CoreFields(), LookFile.Unknown()),
            LookFile.read(JSONObject()))
        assertEquals(FilmSettings(), RecipeSettings.fromNamed(v.live))
        assertEquals(FilmSettings(ev = 0.5f, vignetteEv = -1f),
            RecipeSettings.fromNamed(mapOf("core.ev" to 0.5f, "vignette.ev" to -1f)))
        val all = FilmSettings.fromEngineArray(FloatArray(FilmSettingFields.COUNT) { it + 0.5f }).copy(strength = 1.5f)
        assertEquals(all, RecipeSettings.fromNamed(RecipeSettings.toNamed(all)))
    }

    @Test
    fun variantsMapToModules() {
        for (m in ModuleCatalog.MODULES.filter { it.selectable }) for (variant in m.variants) {
            val o = JSONObject().put("modules", JSONArray().put(m.id)).put("variants", JSONObject().put(m.id, variant))
            val v = LookFile.read(o)
            assertEquals(variant, listOf(variant), v.adjustments.modules)
            assertEquals(LookFile.Unknown(), v.unknown)
            val w = JSONObject().also { LookFile.write(it, v) }
            assertEquals(listOf(m.id), w.getJSONArray("modules").strings())
            assertEquals(variant, w.getJSONObject("variants").getString(m.id))
        }
        // Recipe order stays
        val v = LookFile.read(JSONObject("""{"modules":["veil","glow"],"variants":{"glow":"aura135","veil":"patina35"}}"""))
        assertEquals(listOf("patina35", "aura135"), v.adjustments.modules)
    }

    @Test
    fun boolTextAndListValues() {
        val stroke = """[{"points":[[0,0],[2,0]],"radiusMm":3,"edgeMm":2,"ev":-0.5}]"""
        val o = JSONObject("""{"settings":{"grain.animate_preview":true,"toning.toner":"sepia","dodge.strokes":$stroke,
            "light_leak.attenuation_green":0.5,"graduated.reverse":false,"halation.anti_halation":"remjet",
            "core.push":true,"core.reciprocity_amount":1.25}}""")
        val v = LookFile.read(o)
        assertEquals(mapOf("core.push" to 1f), v.live)
        assertEquals(mapOf("grain.animatePreview" to true, "reciprocity.amount" to 1.25), v.adjustments.values)
        assertEquals(mapOf("toning.toner" to "sepia", "light-leak.attenuation.green" to 0.5, "graduated.reverse" to false,
            "dodge-burn.strokes" to listOf(mapOf("points" to listOf(listOf(0.0, 0.0), listOf(2.0, 0.0)),
                "radiusMm" to 3.0, "edgeMm" to 2.0, "ev" to -0.5))), v.adjustments.moduleValues)
        // The engine does not accept lab parameters of a non-selectable module: they stay preserved as unknown
        assertEquals(LookFile.Unknown(settings = mapOf("halation.anti_halation" to "remjet")), v.unknown)
        assertEquals(v, roundTrip(v))
        val s = JSONObject().also { LookFile.write(it, v) }.getJSONObject("settings")
        assertEquals("remjet", s.getString("halation.anti_halation"))
        assertEquals(true, s.getBoolean("grain.animate_preview"))
        assertEquals("sepia", s.getString("toning.toner"))
        assertEquals(1, s.getJSONArray("dodge.strokes").length())
        assertEquals(1.0, s.getDouble("core.push"), 0.0)
    }

    @Test
    fun coreFieldsRoundTrip() {
        val core = LookFile.CoreFields(listOf("warm112", "pol"), "dachboden20", true)
        val v = LookFile.Values(emptyMap(), Adjustments(), core, LookFile.Unknown())
        val s = JSONObject().also { LookFile.write(it, v) }.getJSONObject("settings")
        assertEquals(listOf("warm112", "pol"), s.getJSONArray("core.filters").strings())
        assertEquals("dachboden20", s.getString("core.film_aging"))
        assertEquals(true, s.getBoolean("core.cross_process"))
        assertEquals(v, roundTrip(v))
        // Core fields that are not set are not in the file
        val empty = JSONObject().also { LookFile.write(it, v.copy(core = LookFile.CoreFields())) }.getJSONObject("settings")
        for (k in LookFile.CORE_NAMES) assertFalse(k, empty.has(k))
        val nulls = LookFile.read(JSONObject("""{"settings":{"core.film_aging":null,"core.filters":[]}}"""))
        assertEquals(LookFile.CoreFields(), nulls.core)
    }

    @Test
    fun strengthClamped() {
        fun live(x: Double) = LookFile.read(JSONObject().put("settings", JSONObject().put("core.strength", x)
            .put("core.ev", 99.0).put("vignette.ev", -40.0))).live
        assertEquals(2f, live(3.0)["core.strength"])
        assertEquals(0f, live(-1.0)["core.strength"])
        assertEquals(1.5f, live(1.5)["core.strength"])
        assertEquals(99f, live(3.0)["core.ev"])
        // LookFile.read limits only core.strength; the import clamps every live control to its range (module.yaml)
        assertEquals(-40f, live(3.0)["vignette.ev"])
        assertEquals(-20f, ModuleValueCheck.clampLive("vignette.ev", -40f))
        assertEquals(0.5f, ModuleValueCheck.clampLive("vignette.ev", 0.5f))
        assertEquals(600f, ModuleValueCheck.clampLive("dust.size_um", 1e5f))
        assertEquals(2f, RecipeSettings.fromNamed(mapOf("core.strength" to 5f)).strength)
    }

    /** Every live number has a range in the catalog (required by the generator), so no import passes it unclamped. */
    @Test
    fun everyLiveNumberHasRange() {
        val missing = ModuleCatalog.PARAMS
            .filter { it.art == ParamArt.LIVE && it.kind == ParamKind.NUMBER && it.range == null }.map { it.name }
        assertEquals(emptyList<String>(), missing)
    }

    @Test
    fun writeOrderIsStable() {
        val live = RecipeSettings.toNamed(FilmSettings())
        val v = LookFile.Values(
            live = live,
            adjustments = Adjustments(groups = mapOf("color" to "warm400"),
                values = mapOf("reciprocity.amount" to 1.5, "halation.radiusUm" to 120.0),
                modules = listOf("verlauf2-weich"), moduleValues = mapOf("graduated.angleDeg" to 12.5)),
            core = LookFile.CoreFields(listOf("warm112"), "dachboden20", true),
            unknown = LookFile.Unknown(settings = linkedMapOf("zz.b" to 1.0, "aa.a" to 2.0)),
        )
        val names = LookFile.settingsEntries(v).map { it.first }
        // Catalog order for everything known, then the core fields, then unknown things in their order
        val known = ModuleCatalog.PARAMS.map { it.name }.filter {
            it in live || it in setOf("core.reciprocity_amount", "halation.radius_um", "graduated.angle_deg")
        }
        assertEquals(known + LookFile.CORE_NAMES + listOf("zz.b", "aa.a"), names)
        // all live controls, three baked values, the core fields, two unknown names
        assertEquals(FilmSettingFields.COUNT + 3 + LookFile.CORE_NAMES.size + 2, names.size)
        // A different insertion order of the inputs changes nothing
        val shuffled = v.copy(live = live.entries.reversed().associate { it.key to it.value },
            adjustments = v.adjustments.copy(values = v.adjustments.values.entries.reversed().associate { it.key to it.value }))
        assertEquals(LookFile.settingsEntries(v), LookFile.settingsEntries(shuffled))
    }

    @Test
    fun majorVersion() {
        assertEquals(1, LookFile.major(null))
        assertEquals(1, LookFile.major("nlg.recipe"))
        assertEquals(3, LookFile.major("nlg.recipe/3"))
        assertEquals(4, LookFile.major("nlg.preset-share/4.2"))
        assertEquals(3, LookFile.major("3"))
        assertEquals(3, LookFile.major("3.1"))
        assertEquals(1, LookFile.major("nlg.recipe/"))
        assertEquals(1, LookFile.majorOf(JSONObject()))
        assertEquals(3, LookFile.majorOf(JSONObject().put("format", 3)))
        assertEquals(3, LookFile.majorOf(JSONObject().put("format", 3.5)))
        assertEquals(3, LookFile.majorOf(JSONObject().put("format", "nlg.userpreset/3")))
    }

    @Test
    fun unknownVariantKeepsItsType() {
        val o = JSONObject("""{"modules":["graduated"],"variants":{"graduated":5,"zukunft":{"a":[1,true]}}}""")
        val v = LookFile.read(o)
        assertEquals(emptyList<String>(), v.adjustments.modules)
        assertEquals(listOf("graduated"), v.unknown.modules)
        assertEquals(mapOf("graduated" to 5.0, "zukunft" to mapOf("a" to listOf(1.0, true))), v.unknown.variants)
        val w = JSONObject().also { LookFile.write(it, v) }.getJSONObject("variants")
        assertEquals(5, w.getInt("graduated"))
        assertTrue(w.get("graduated") is Number)
        assertTrue(w.getJSONObject("zukunft").getJSONArray("a").getBoolean(1))
        assertEquals(v, roundTrip(v))
    }

    @Test
    fun unknownModuleEntryKeepsItsType() {
        // Entries in modules that are not text stay raw and are written unchanged in their place
        val o = JSONObject("""{"modules":[{"id":"zukunft","v":[1,2]},"glow",7],"variants":{"glow":"aura135"}}""")
        val v = LookFile.read(o)
        assertEquals(listOf("aura135"), v.adjustments.modules)
        assertEquals(listOf(mapOf("id" to "zukunft", "v" to listOf(1.0, 2.0)), 7.0), v.unknown.modules)
        val m = JSONObject().also { LookFile.write(it, v) }.getJSONArray("modules")
        assertEquals(3, m.length())
        assertEquals("zukunft", m.getJSONObject(0).getString("id"))
        assertEquals(2, m.getJSONObject(0).getJSONArray("v").getInt(1))
        assertEquals("glow", m.getString(1))
        assertTrue(m.get(2) is Number)
        assertEquals(7, m.getInt(2))
        assertEquals(v, roundTrip(v))
    }

    @Test
    fun knownModuleWithNewVariantIsWrittenOnce() {
        // graduated with an unknown variant stays unknown; if the user chooses a known one, the module appears once
        val v = LookFile.read(JSONObject("""{"modules":["glow","graduated"],"variants":{"graduated":"neu","glow":"aura135"}}"""))
        assertEquals(listOf("graduated"), v.unknown.modules)
        val chosen = v.copy(adjustments = v.adjustments.copy(modules = listOf("aura135", "verlauf2-weich")))
        val w = JSONObject().also { LookFile.write(it, chosen) }
        assertEquals(listOf("glow", "graduated"), w.getJSONArray("modules").strings())
        assertEquals("verlauf2-weich", w.getJSONObject("variants").getString("graduated"))
        assertEquals(listOf("aura135", "verlauf2-weich"), LookFile.read(w).adjustments.modules)
        // Without a new choice the unknown variant is preserved
        val kept = JSONObject().also { LookFile.write(it, v) }
        assertEquals(listOf("glow", "graduated"), kept.getJSONArray("modules").strings())
        assertEquals("neu", kept.getJSONObject("variants").getString("graduated"))
    }

    @Test
    fun moduleWithoutVariantRoundTrips() {
        // Selectable module without an entry in variants (Plan 4b): module ID in Adjustments.modules, the engine
        // fills in default values; written again without variants
        val v = LookFile.read(JSONObject("""{"modules":["graduated","glow"],"variants":{"glow":"aura135"},
            "settings":{"graduated.angle_deg":30}}"""))
        assertEquals(listOf("graduated", "aura135"), v.adjustments.modules)
        assertEquals(mapOf("graduated.angleDeg" to 30.0), v.adjustments.moduleValues)
        assertTrue(v.unknown.modules.isEmpty() && v.unknown.variants.isEmpty())
        val w = JSONObject().also { LookFile.write(it, v) }
        assertEquals(listOf("graduated", "glow"), w.getJSONArray("modules").strings())
        assertFalse(w.getJSONObject("variants").has("graduated"))
        assertEquals("aura135", w.getJSONObject("variants").getString("glow"))
        assertEquals(v, roundTrip(v))
        // A module only once: a second entry stays unknown (like with variants)
        val twice = LookFile.read(JSONObject("""{"modules":["graduated","graduated"]}"""))
        assertEquals(listOf("graduated"), twice.adjustments.modules)
        assertEquals(listOf("graduated"), twice.unknown.modules)
    }

    @Test
    fun nonSelectableModuleStaysUnknown() {
        // halation is not selectable: it is preserved but has no effect (does not go to the engine)
        val v = LookFile.read(JSONObject("""{"modules":["halation","graduated","core"]}"""))
        assertEquals(listOf("graduated"), v.adjustments.modules)
        assertEquals(listOf("halation", "core"), v.unknown.modules)
        val w = JSONObject().also { LookFile.write(it, v) }
        assertEquals(listOf("halation", "graduated", "core"), w.getJSONArray("modules").strings())
        assertEquals(0, w.getJSONObject("variants").length())
    }

    @Test
    fun errorsAreIllegalArgument() {
        fun fails(json: String, msg: String? = null) {
            val e = runCatching { LookFile.read(JSONObject(json)) }.exceptionOrNull()
            assertTrue("$json: $e", e is IllegalArgumentException)
            if (msg != null) assertEquals(msg, e!!.message)
        }
        fails("""{"settings":{"core.ev":"hell"}}""")
        fails("""{"settings":{"toning.toner":"gold"}}""", "toning.toner: choice gold not allowed")
        fails("""{"settings":{"dodge.strokes":[{"points":[]}]}}""", "dodge-burn.strokes[0].points: 1 to 64 points expected")
        fails("""{"settings":{"dodge.strokes":[{"points":[[0,0]],"ev":-5}]}}""",
            "dodge-burn.strokes[0].ev: number in -3 to 3 expected")
    }
}
