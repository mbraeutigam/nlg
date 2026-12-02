package app.nlg.core.presets

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Schema from the pack, adjustments and own presets (docs/12 M5). */
class PluginSchemaTest {
    @get:Rule val tmp = TemporaryFolder()

    private val packs = File("src/main/assets/packs")
    private val schema by lazy { PluginSchema.parse(JSONObject(File(packs, "schema.json").readText())) }

    @Test
    fun schemaFromPackHasGroupsAndDevices() {
        assertEquals("color", schema.groups.first())
        assertTrue(schema.mixable.containsAll(listOf("halation", "sharpness", "grain", "reciprocity")))
        val push = schema.param("develop.pushPull")!!
        assertEquals(PluginSchema.Device.Live("push"), push.device)
        assertTrue(push.basic)
        assertEquals(-2f..3f, push.range)
        assertEquals(PluginSchema.Device.Live("grain", relative = true), schema.param("grain.strength")!!.device)
        assertEquals(PluginSchema.Device.Live("filtrationCc", index = 2), schema.param("scan.filtration.y")!!.device)
        assertEquals(PluginSchema.Device.Bake, schema.param("halation.radiusUm")!!.device)
        assertEquals(PluginSchema.Device.Lab, schema.param("grain.rmsGranularity")!!.device)
        assertEquals("sharpness", schema.groupOf("adjacency"))
        assertTrue(schema.params("grain").any { it.key == "grain.sizeFactor" })
    }

    /** Schema format 2 (modules carry their parameters) yields the same controls as format 1 at the start of Plan 3. */
    @Test
    fun v2ResolvesLikeV1() {
        val v1 = PluginSchema.parse(JSONObject(File("src/test/resources/packs/schema_v1.json").readText()))
        assertEquals(v1.groups, schema.groups)
        assertEquals(v1.mixable, schema.mixable)
        assertEquals(v1.plugins.keys.toList(), schema.plugins.keys.toList())
        for ((short, plugin) in v1.plugins) assertEquals(short, plugin, schema.plugins[short])
    }

    @Test
    fun everyFilmHasValuesForItsPlugins() {
        for (dir in File(packs, "films").listFiles()!!) {
            val values = JSONObject(File(dir, "film.json").readText()).getJSONObject("values")
            assertTrue(dir.name, values.has("develop.pushPull") && values.has("grain.strength"))
            for (k in values.keys()) assertTrue("${dir.name}: $k", schema.param(k) != null)
        }
    }

    @Test
    fun adjustmentsRoundTripAndGroupReplacesValues() {
        val a = Adjustments().withValue("halation.radiusUm", 200.0).withValue("grain.sizeFactor", 1.5)
            .withValue("grain.animatePreview", false)
        val back = Adjustments.fromJson(JSONObject(a.engineJson()!!))
        assertEquals(a, back)
        // Adopt grain: baked values of the grain group no longer apply, others stay
        val g = a.withGroup("grain", "bwneutral400", schema)
        assertEquals(mapOf("grain" to "bwneutral400"), g.groups)
        assertEquals(setOf("halation.radiusUm"), g.values.keys)
        assertTrue(g.withGroup("grain", null, schema).groups.isEmpty())
        assertNull(Adjustments().engineJson())
        assertTrue(a.withValue("halation.radiusUm", null).values.keys == setOf("grain.sizeFactor", "grain.animatePreview"))
    }

    @Test
    fun userPresetsAreStoredAndListed() {
        val store = UserPresets(tmp.newFolder("presets"))
        val p = UserPreset(id = UserPreset.newId(), name = "Mein Warm", film = "warm400", output = "neutral",
            filters = listOf("warm112"), cctK = 5503.0, settings = mapOf("core.push" to 1f, "core.filtration_cc_0" to 0f,
                "core.filtration_cc_1" to 5f, "core.filtration_cc_2" to -5f),
            adjustments = Adjustments(mapOf("grain" to "bwneutral400"), mapOf("halation.radiusUm" to 180.0)), createdAt = 2)
        val q = p.copy(id = UserPreset.newId(), name = "Zweites", look = p.look.copy(aging = "zimmer10", cross = true, cctK = null),
            createdAt = 1)
        store.save(p)
        store.save(q)
        assertEquals(listOf("Zweites", "Mein Warm"), store.all().map { it.name })
        assertEquals(p, store.get(p.id))
        store.delete(q.id)
        assertEquals(listOf(p), store.all())
        assertFalse(runCatching { store.get("../x") }.isSuccess)
    }

    /** Adopting or resetting a group leaves blocks and their values in place. */
    @Test
    fun withGroupKeepsModules() {
        val a = Adjustments(values = mapOf("grain.sizeFactor" to 1.5), modules = listOf("verlauf2-weich"),
            moduleValues = mapOf("graduated.angleDeg" to 12.5))
        for (g in listOf(a.withGroup("grain", "bwneutral400", schema), a.withGroup("grain", null, schema))) {
            assertEquals(a.modules, g.modules)
            assertEquals(a.moduleValues, g.moduleValues)
        }
    }

    /** modules[<module>].plugin must be the plugin that refers to the entry (like read_schema in the engine). */
    @Test
    fun moduleEntryPluginMustMatch() {
        fun schemaWith(owner: String) = JSONObject("""{"groups": ["halation"], "modules": {"halation": {"plugin":
            "$owner", "params": [{"name": "radius_um", "path": "radiusUm", "kind": "number", "device": "bake"}]}},
            "plugins": {"halation": {"id": "nlg.op.halation", "group": "halation", "module": "halation"}}}""")
        assertEquals("halation.radiusUm", PluginSchema.parse(schemaWith("halation")).param("halation.radiusUm")?.key)
        val e = runCatching { PluginSchema.parse(schemaWith("grain")) }.exceptionOrNull()
        assertTrue(e is IllegalArgumentException)
        assertEquals("schema.json: modules.halation.plugin is \"grain\", expected \"halation\"", e!!.message)
    }

    /** Block values of all kinds (R46): text, list (brush stroke), dotted path and switch survive fromJson → toJson. */
    @Test
    fun moduleValuesKeepKinds() {
        val text = """{"groups": {}, "values": {}, "modules": ["pinsel", "selen", "balgen"], "moduleValues": {
            "toning.toner": "sepia", "light-leak.attenuation.green": 0.5, "graduated.reverse": true,
            "dodge-burn.strokes": [{"points": [[-6, 2], [0.5, 0]], "radiusMm": 4, "ev": -0.7, "exposure": "both"}],
            "light-leak.seed": 7}}"""
        val a = Adjustments.fromJson(JSONObject(text))
        assertEquals("sepia", a.moduleValues["toning.toner"])
        assertEquals(0.5, a.moduleValues["light-leak.attenuation.green"])
        assertEquals(true, a.moduleValues["graduated.reverse"])
        assertEquals(7.0, a.moduleValues["light-leak.seed"])
        val stroke = mapOf("points" to listOf(listOf(-6.0, 2.0), listOf(0.5, 0.0)), "radiusMm" to 4.0, "ev" to -0.7,
            "exposure" to "both")
        assertEquals(listOf(stroke), a.moduleValues["dodge-burn.strokes"])
        val back = Adjustments.fromJson(JSONObject(a.engineJson()!!))
        assertEquals(a, back)
        assertEquals(a.engineJson(), back.engineJson())
        // Existing numeric values stay byte-identical in the adjustment JSON (reference: toJson before R46 with JSONObject(Map))
        val numbers = mapOf("graduated.angleDeg" to 12.5, "light-leak.seed" to 7.0)
        val before = JSONObject().apply {
            put("groups", JSONObject(emptyMap<String, String>()))
            put("values", JSONObject(emptyMap<String, Any>()))
            put("modules", org.json.JSONArray(listOf("verlauf2-weich")))
            put("moduleValues", JSONObject(numbers))
        }.toString()
        assertEquals(before, Adjustments(modules = listOf("verlauf2-weich"), moduleValues = numbers).engineJson())
        assertTrue(before, """"light-leak.seed":7""" in before && """"graduated.angleDeg":12.5""" in before)
        // null and objects are not block values
        for (bad in listOf("null", """{"green": 0.5}""")) {
            val o = JSONObject("""{"moduleValues": {"light-leak.attenuation": $bad}}""")
            assertTrue(bad, runCatching { Adjustments.fromJson(o) }.exceptionOrNull() is IllegalArgumentException)
        }
    }

    /** Broken file: get returns null like all() instead of throwing. */
    @Test
    fun brokenUserPresetFileGivesNull() {
        val dir = tmp.newFolder("presets")
        File(dir, "u-kaputt.json").writeText("{ kein json")
        val store = UserPresets(dir)
        assertNull(store.get("u-kaputt"))
        assertTrue(store.all().isEmpty())
    }
}
