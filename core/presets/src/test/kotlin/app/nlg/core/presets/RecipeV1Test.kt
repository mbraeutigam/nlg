package app.nlg.core.presets

import app.nlg.core.engine.FilmSettingFields
import app.nlg.core.engine.RecipeSettings
import app.nlg.core.engine.Viewfinder.FilmSettings
import app.nlg.core.engine.get
import app.nlg.core.engine.with
import app.nlg.core.presets.gen.ModuleCatalog
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Migration table of the formats before 3 ([RecipeV1]): complete, targets in the catalog, same result as the old reader. */
class RecipeV1Test {
    @Test
    fun coversAllOldNames() {
        val expanded = RecipeV1.BASE_KEYS.flatMap { (k, n) -> if (n == 1) listOf(k) else List(n) { "$k[$it]" } } +
            RecipeV1.LENS_ORDER
        assertEquals(56, RecipeV1.SETTING_NAMES.size)
        assertEquals(expanded, RecipeV1.SETTING_NAMES.keys.toList())
        // The old names are frozen (56 as an anchor); the engine knows them all, new controls (without legacy, name
        // with a dot) are added
        assertTrue(FilmSettingFields.NAMES.containsAll(RecipeV1.SETTING_NAMES.keys))
        assertTrue(FilmSettingFields.NAMES.filter { it !in RecipeV1.SETTING_NAMES }.all { '.' in it })
        assertEquals(41, RecipeV1.LENS_ORDER.size)
        assertEquals(RecipeV1.LENS_ORDER.size, RecipeV1.LENS_GROUP_ENDS.last())

        val bakeKeys = listOf("halation.radiusUm", "halation.strength.red", "halation.strength.green",
            "halation.strength.blue", "adjacency.amount.red", "adjacency.amount.green", "adjacency.amount.blue",
            "adjacency.radiusUm.red", "adjacency.radiusUm.green", "adjacency.radiusUm.blue", "grain.sizeFactor",
            "grain.animatePreview", "reciprocity.amount")
        assertTrue(RecipeV1.PACK_KEYS.keys.containsAll(bakeKeys))
        val selectable = ModuleCatalog.MODULES.filter { it.selectable }.map { it.id }.toSet()
        val moduleKeys = ModuleCatalog.PARAMS.filter { it.module in selectable }.map { it.packKey!! }
        assertTrue(moduleKeys.isNotEmpty())
        assertTrue(RecipeV1.PACK_KEYS.keys.containsAll(moduleKeys))
        assertEquals(bakeKeys.size + moduleKeys.size, RecipeV1.PACK_KEYS.size)

        assertEquals(25, RecipeV1.VARIANT_MODULE.size)
        assertEquals(ModuleCatalog.MODULES.flatMap { it.variants }.toSet(), RecipeV1.VARIANT_MODULE.keys)
        assertEquals(3, RecipeV1.CORE_FIELDS.size)
    }

    /**
     * Independent anchor: the 56 control names of the formats before 3 in the old order, taken verbatim from the
     * hand-written table (94c321be:engine/src/film/film_settings_fields.h), not derived from the generator.
     */
    @Test
    fun settingNamesMatchOldTable() {
        val old = listOf(
            "ev", "push", "contrast", "grain", "brightnessEv", "filtrationCc[0]", "filtrationCc[1]",
            "filtrationCc[2]", "printerPoints[0]", "printerPoints[1]", "printerPoints[2]", "halation", "adjacency",
            "shadows", "strength", "lateralCa", "vignetteEv", "vignetteShape", "fringe", "fringeWidthUm",
            "fringeThresholdEv", "fringeMode", "fringeHue", "crossShadowHue", "crossShadow", "crossHighHue",
            "crossHigh", "misregRxUm", "misregRyUm", "misregBxUm", "misregByUm", "fade", "fadeLight", "yellowing",
            "paperTexture", "textureUm", "dust", "dustUm", "scratches", "lateralCaCenter", "lateralCaColorInner",
            "lateralCaColorOuter", "lateralCaType", "lateralCaProfile", "bloom", "highlights", "bloomHighlights",
            "splitShadowHue", "splitShadow", "splitHighHue", "splitHigh", "splitBalance", "matte", "bloomTint",
            "bloomTintHue", "bloomNeutral",
        )
        assertEquals(56, old.size)
        assertEquals(old, RecipeV1.SETTING_NAMES.keys.toList())
    }

    @Test
    fun targetsExistInCatalog() {
        for (q in RecipeV1.SETTING_NAMES.values) {
            assertEquals(q, ParamArt.LIVE, ModuleCatalog.param(q)?.art)
        }
        for ((old, q) in RecipeV1.PACK_KEYS) {
            val p = ModuleCatalog.param(q)
            assertNotNull(q, p)
            assertEquals(q, old, p!!.packKey)
        }
        for ((variant, module) in RecipeV1.VARIANT_MODULE) assertEquals(variant, module, ModuleCatalog.moduleOfVariant(variant))
        assertEquals(LookFile.CORE_NAMES, RecipeV1.CORE_FIELDS.values.toList())
        for (q in LookFile.CORE_NAMES) {
            assertNull(q, ModuleCatalog.param(q))
            assertTrue(q, q.startsWith("core."))
        }
    }

    @Test
    fun migrationMatchesFrozenReader() {
        // Inputs as in the former RecipeSettingsGoldenTest; JSON has no NaN, the case is dropped
        val distinct = fromOldOrder(FloatArray(56) { it + 0.5f })
        val inputs = mutableListOf<Map<String, List<Float>>>(
            emptyMap(), mapOf("ev" to listOf(0.3f)), mapOf("ev" to emptyList()), mapOf("ev" to listOf(1f, 2f)),
            mapOf("filtrationCc" to listOf(1f, 2f)), mapOf("filtrationCc" to listOf(1f, 2f, 3f)),
            mapOf("filtrationCc" to listOf(1f, 2f, 3f, 4f)), mapOf("printerPoints" to listOf(4f, 5f, 6f)),
            mapOf("strength" to listOf(3f)), mapOf("strength" to listOf(-1f)),
            mapOf("unknown" to listOf(9f), "grain" to listOf(0.2f)), oldMap(distinct),
            oldMap(FilmSettings()),
        )
        for (n in 0..60) inputs += mapOf("lens" to List(n) { 1000f + it }, "push" to listOf(1f))
        for (m in inputs) for (format in listOf(null, "nlg.recipe/1", "nlg.userpreset/1")) {
            val old = JSONObject().put("settings", oldJson(m))
            format?.let { old.put("format", it) }
            assertTrue(RecipeV1.isOld(old))
            val v = LookFile.read(RecipeV1.toV3(old))
            assertEquals("$format $m", fromOld(m), RecipeSettings.fromNamed(v.live))
        }
    }

    @Test
    fun oldVersionsOnly() {
        fun f(s: String?) = JSONObject().apply { s?.let { put("format", it) } }
        assertTrue(RecipeV1.isOld(f(null)))
        assertTrue(RecipeV1.isOld(f("nlg.recipe/1")))
        assertTrue(RecipeV1.isOld(f("nlg.recipe/1.9")))
        assertTrue(RecipeV1.isOld(f("nlg.recipe/2")))
        assertFalse(RecipeV1.isOld(f("nlg.recipe/3")))
        assertFalse(RecipeV1.isOld(f("nlg.recipe/3.1")))
        assertFalse(RecipeV1.isOld(f("nlg.userpreset/4")))
        // Per format with a matching prefix
        for (prefix in listOf("nlg.recipe/", "nlg.userpreset/", "nlg.preset-share/")) {
            assertTrue(prefix, RecipeV1.isOld(f("${prefix}1")))
            assertFalse(prefix, RecipeV1.isOld(f("${prefix}3")))
            assertFalse(prefix, RecipeV1.isOld(f("${prefix}4.2")))
        }
        // Major version independent of the prefix, also without a slash and as a number (LookMemory writes "format": 3)
        assertFalse(RecipeV1.isOld(f("fremd/3")))
        assertTrue(RecipeV1.isOld(f("fremd/1")))
        assertFalse(RecipeV1.isOld(f("3")))
        assertTrue(RecipeV1.isOld(f("2")))
        assertFalse(RecipeV1.isOld(JSONObject().put("format", 3)))
        assertFalse(RecipeV1.isOld(JSONObject().put("format", 4)))
        assertTrue(RecipeV1.isOld(JSONObject().put("format", 1)))
        assertTrue(RecipeV1.isOld(JSONObject().put("format", JSONObject.NULL)))
        assertTrue(RecipeV1.isOld(f("unsinn")))
    }

    @Test
    fun movesAdjustModulesAndCoreFields() {
        val old = JSONObject("""{"format":"nlg.userpreset/1","name":"Kino","film":"warm400","output":"neutral",
            "settings":{"ev":[0.5],"zukunft":[7,8]},"lensNamed":{"lateralCa":1},
            "filters":["warm112","pol"],"aging":"dachboden20","cross":true,
            "adjust":{"groups":{"color":"warm400"},"values":{"halation.radiusUm":120,"grain.animatePreview":true,
              "film-exposure.gamma":0.75,"reciprocity.amount":1.5},
              "moduleValues":{"graduated.angleDeg":12.5,"light-leak.attenuation.green":0.5,"graduated.neu":1},
              "modules":["verlauf2-weich","unbekannt","verlauf3-hart","rueckwand"]}}""")
        val o = RecipeV1.toV3(old)
        assertEquals("nlg.userpreset/1", o.getString("format"))
        assertEquals("Kino", o.getString("name"))
        assertEquals("warm400", o.getString("film"))
        for (k in listOf("adjust", "lensNamed", "filters", "aging", "cross")) assertFalse(k, o.has(k))
        val s = o.getJSONObject("settings")
        assertEquals(0.5, s.getDouble("core.ev"), 0.0)
        assertEquals(JSONArray(listOf(7, 8)).toString(), s.getJSONArray("zukunft").toString())
        assertEquals(120.0, s.getDouble("halation.radius_um"), 0.0)
        assertEquals(true, s.getBoolean("grain.animate_preview"))
        assertEquals(1.5, s.getDouble("core.reciprocity_amount"), 0.0)
        assertEquals(0.75, s.getDouble("film-exposure.gamma"), 0.0)
        assertEquals(12.5, s.getDouble("graduated.angle_deg"), 0.0)
        assertEquals(0.5, s.getDouble("light_leak.attenuation_green"), 0.0)
        assertEquals(1, s.getInt("graduated.neu"))
        assertEquals(listOf("warm112", "pol"), s.getJSONArray("core.filters").let { a -> List(a.length()) { a.getString(it) } })
        assertEquals("dachboden20", s.getString("core.film_aging"))
        assertEquals(true, s.getBoolean("core.cross_process"))
        assertEquals(12, s.length())
        // A second variant of the same module (today only the first takes effect) and an unknown variant are preserved as an entry
        val mods = o.getJSONArray("modules").let { a -> List(a.length()) { a.getString(it) } }
        assertEquals(listOf("graduated", "unbekannt", "verlauf3-hart", "light_leak"), mods)
        val vars = o.getJSONObject("variants")
        assertEquals(2, vars.length())
        assertEquals("verlauf2-weich", vars.getString("graduated"))
        assertEquals("rueckwand", vars.getString("light_leak"))
        assertEquals("warm400", o.getJSONObject("groups").getString("color"))

        val v = LookFile.read(o)
        assertEquals(listOf("verlauf2-weich", "rueckwand"), v.adjustments.modules)
        assertEquals(mapOf("halation.radiusUm" to 120.0, "grain.animatePreview" to true, "reciprocity.amount" to 1.5),
            v.adjustments.values)
        assertEquals(mapOf("graduated.angleDeg" to 12.5, "light-leak.attenuation.green" to 0.5), v.adjustments.moduleValues)
        assertEquals(LookFile.CoreFields(listOf("warm112", "pol"), "dachboden20", true), v.core)
        assertEquals(listOf("unbekannt", "verlauf3-hart"), v.unknown.modules)
        assertEquals(setOf("zukunft", "film-exposure.gamma", "graduated.neu"), v.unknown.settings.keys)
    }

    @Test
    fun emptyCoreFieldsAreNotWritten() {
        val o = RecipeV1.toV3(JSONObject("""{"filters":[],"aging":null,"cross":false}"""))
        assertEquals(0, o.getJSONObject("settings").length())
        val p = RecipeV1.toV3(JSONObject("""{"settings":{}}"""))
        assertEquals(0, p.getJSONObject("settings").length())
        assertEquals(0, p.getJSONArray("modules").length())
        assertFalse(p.has("format"))
    }

    /** Old recipe (format 1) with all controls; from the former RecipeSettingsGoldenTest, bit-exact. */
    @Test
    fun goldenJsonReadsBack() {
        val distinct = fromOldOrder(FloatArray(56) { it + 0.5f })
        for ((text, want) in listOf(GOLDEN to distinct.copy(strength = 2f), GOLDEN_DEFAULTS to FilmSettings())) {
            val old = JSONObject().put("format", "nlg.recipe/1").put("settings", JSONObject(text))
            assertEquals(want, RecipeSettings.fromNamed(LookFile.read(RecipeV1.toV3(old)).live))
        }
    }

    /** Controls in format 1 (former RecipeSettings.map): base controls under their name, blocks as the list "lens". */
    private fun oldMap(s: FilmSettings): Map<String, List<Float>> {
        val v = oldOrder(s)
        val m = LinkedHashMap<String, List<Float>>()
        var i = 0
        for ((k, n) in RecipeV1.BASE_KEYS) {
            m[k] = v.copyOfRange(i, i + n).toList()
            i += n
        }
        m["lens"] = v.copyOfRange(i, v.size).toList()
        return m
    }

    /** Controls as JSON in format 1 (former settingsToJson). */
    private fun oldJson(m: Map<String, List<Float>>): JSONObject =
        JSONObject().apply { m.forEach { (k, v) -> put(k, JSONArray(v.map { it.toDouble() })) } }

    /**
     * Version of RecipeSettings.from before the control table (2026-11-21), from the former RecipeSettingsGoldenTest,
     * including the logic of the former FilmSettings.withLens: lens from index 15 to the end of the last complete
     * group, missing values stay default.
     */
    private fun fromOld(m: Map<String, List<Float>>): FilmSettings {
        val d = FilmSettings()
        fun one(k: String, def: Float) = m[k]?.firstOrNull() ?: def
        val st = FilmSettings(
            ev = one("ev", d.ev), push = one("push", d.push), contrast = one("contrast", d.contrast),
            grain = one("grain", d.grain), brightnessEv = one("brightnessEv", d.brightnessEv),
            filtrationCc = m["filtrationCc"]?.takeIf { it.size == 3 } ?: d.filtrationCc,
            printerPoints = m["printerPoints"]?.takeIf { it.size == 3 } ?: d.printerPoints,
            halation = one("halation", d.halation), adjacency = one("adjacency", d.adjacency),
            shadows = one("shadows", d.shadows),
            strength = one("strength", d.strength).coerceIn(0f, 2f),
        )
        val lens = m["lens"]?.takeIf { it.size >= 12 } ?: return st
        val ends = intArrayOf(12, 24, 25, 27, 29, 30, 31, 32, 37, 38, 40, 41)
        val n = ends.lastOrNull { it <= lens.size } ?: 0
        val v = oldOrder(st)
        for (i in 0 until n) v[15 + i] = lens[i]
        return fromOldOrder(v)
    }

    /**
     * Values in the order of the table before Plan 4a, task 8 (= format 1, frozen in RecipeV1.SETTING_NAMES);
     * the engine order has followed the modules since.
     */
    private fun oldOrder(s: FilmSettings): FloatArray = RecipeV1.SETTING_NAMES.values.map { s[it]!! }.toFloatArray()

    /** Counterpart to [oldOrder]. */
    private fun fromOldOrder(v: FloatArray): FilmSettings =
        RecipeV1.SETTING_NAMES.values.foldIndexed(FilmSettings()) { i, s, q -> s.with(q, v[i]) }

    private companion object {
        // Key order here as in the JSON library of the unit tests (HashMap), not as on Android
        const val GOLDEN =
            """{"ev":[0.5],"strength":[14.5],"printerPoints":[8.5,9.5,10.5],"contrast":[2.5],"adjacency":[12.5],"shadows":[13.5],"brightnessEv":[4.5],"grain":[3.5],"lens":[15.5,16.5,17.5,18.5,19.5,20.5,21.5,22.5,23.5,24.5,25.5,26.5,27.5,28.5,29.5,30.5,31.5,32.5,33.5,34.5,35.5,36.5,37.5,38.5,39.5,40.5,41.5,42.5,43.5,44.5,45.5,46.5,47.5,48.5,49.5,50.5,51.5,52.5,53.5,54.5,55.5],"filtrationCc":[5.5,6.5,7.5],"halation":[11.5],"push":[1.5]}"""
        const val GOLDEN_DEFAULTS =
            """{"ev":[0],"strength":[1],"printerPoints":[0,0,0],"contrast":[1],"adjacency":[1],"shadows":[0],"brightnessEv":[0],"grain":[1],"lens":[0,0,0.5,0,20,2.5,0,285,120,0,300,0,0,0,0,0,0,0,0,0,80,0,40,0,0,0.75,0.6600000262260437,0,1,0,0,0.75,220,0,45,0,0,0,0,30,0],"filtrationCc":[0,0,0],"halation":[1],"push":[0]}"""
    }
}
