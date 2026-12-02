package app.nlg.core.presets

import app.nlg.core.presets.gen.ModuleCatalog
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Content check of the block values ([ModuleValueCheck]) with the same cases and messages as engine and lab. */
class ModuleValueCheckTest {
    private val cases = JSONObject(File("../../lab/tests/data/module_values_cases.json").readText()).getJSONObject("cases")

    /** Does the kind of the value match the catalog parameter? Only then does the content check apply (otherwise the variant reports). */
    private fun kindMatches(key: String, v: Any?): Boolean {
        val p = ModuleCatalog.byPackKey(key) ?: return false
        return (v is String && p.kind == ParamKind.ENUM) || (v is List<*> && p.kind == ParamKind.LIST)
    }

    @Test
    fun sameMessagesAsEngineAndLab() {
        var errors = 0
        var accepted = 0
        for (name in cases.keys()) {
            val c = cases.getJSONObject(name)
            val values = c.getJSONObject("moduleValues")
            val results = values.keys().asSequence().map { k ->
                val v = Adjustments.fromJsonValue(values.get(k))
                Triple(k, v, runCatching { ModuleValueCheck.checkContent(k, v) }.exceptionOrNull())
            }.toList()
            if (c.has("expect")) {
                results.forEach { (k, _, e) -> assertEquals("$name $k", null, e?.message) }
                accepted++
            } else {
                // Content error with a matching kind: same message as engine and lab
                val content = results.filter { (k, v, _) -> kindMatches(k, v) }
                if (content.isEmpty()) continue
                assertEquals(name, c.getString("error"), content.firstNotNullOfOrNull { it.third }?.message)
                errors++
            }
        }
        assertTrue("Error cases $errors", errors >= 15)
        assertTrue("Acceptance cases $accepted", accepted >= 10)
    }

    @Test
    fun nonFiniteNumbersInListsAreRejected() {
        val stroke = { ev: Double -> listOf(mapOf("points" to listOf(listOf(0.0, 0.0)), "ev" to ev)) }
        for (bad in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            val e = runCatching { ModuleValueCheck.checkContent("dodge-burn.strokes", stroke(bad)) }.exceptionOrNull()
            assertEquals("dodge-burn.strokes[0].ev: number in -3 to 3 expected", e?.message)
            val p = listOf(mapOf("points" to listOf(listOf(0.0, bad))))
            val ep = runCatching { ModuleValueCheck.checkContent("dodge-burn.strokes", p) }.exceptionOrNull()
            assertEquals("dodge-burn.strokes[0].points[0]: point [x, y] in -100 to 100 mm expected", ep?.message)
            val en = runCatching { ModuleValueCheck.checkContent("graduated.angleDeg", bad) }.exceptionOrNull()
            assertEquals("Value graduated.angleDeg: number expected", en?.message)
        }
    }

    @Test
    fun importClampsNumbersAndChecksKind() {
        val r = ModuleCatalog.byPackKey("multi-exposure.evEach")!!.range!!
        assertEquals(r.start, ModuleValueCheck.forImport("multi-exposure.evEach", -100.0))
        assertEquals(r.endInclusive, ModuleValueCheck.forImport("multi-exposure.evEach", 100.0))
        assertEquals(-1.0, ModuleValueCheck.forImport("multi-exposure.evEach", -1.0))
        assertEquals("sepia", ModuleValueCheck.forImport("toning.toner", "sepia"))
        assertEquals(true, ModuleValueCheck.forImport("graduated.reverse", true))
        fun msg(k: String, v: Any) = runCatching { ModuleValueCheck.forImport(k, v) }.exceptionOrNull()?.message
        assertEquals("graduated.angleDeg: type mismatch (expected number)", msg("graduated.angleDeg", "30"))
        // Number for a switch like engine and lab (case schalter_aus_zahl): ≠ 0 = on
        assertEquals(true, ModuleValueCheck.forImport("graduated.reverse", 1.0))
        assertEquals(false, ModuleValueCheck.forImport("graduated.reverse", 0.0))
        assertEquals("graduated.reverse: type mismatch (expected switch)", msg("graduated.reverse", "ja"))
        // Pack key without a parameter of a selectable module: rejected like in the engine
        assertEquals("graduated.unbekannt: unknown value", msg("graduated.unbekannt", 1.0))
        assertEquals("grain.sizeFactor: unknown value", msg("grain.sizeFactor", 1.0))
        // Long foreign texts appear shortened in the message
        assertEquals("toning.toner: choice ${"x".repeat(40)}… not allowed", msg("toning.toner", "x".repeat(100)))
        assertEquals("toning.toner: type mismatch (expected text)", msg("toning.toner", listOf("sepia")))
        assertEquals("toning.toner: choice gold not allowed", msg("toning.toner", "gold"))
        assertEquals("dodge-burn.strokes: type mismatch (expected list)", msg("dodge-burn.strokes", 1.0))
        assertEquals("dodge-burn.strokes: at most 16 strokes",
            msg("dodge-burn.strokes", List(17) { mapOf("points" to listOf(listOf(0.0, 0.0))) }))
    }

    /**
     * Generic checker [ModuleValueCheck.checkList] with a schema built in the test (a second list next to the
     * brush strokes): same cases and messages as pack_list_schema_generic (engine) and
     * test_generic_list_checker_tmp_module (lab).
     */
    @Test
    fun genericListSchema() {
        val schema = ListSchema(maxItems = 2, noun = "mark", nounPlural = "marks", fields = listOf(
            ListField("mode", ListFieldKind.ENUM, optional = false, range = null, minCount = 0, maxCount = 0,
                unit = "", choices = listOf("a", "b")),
            ListField("pts", ListFieldKind.POINTS, optional = true, range = 0.0..1.0, minCount = 0, maxCount = 1,
                unit = "px", choices = emptyList()),
            ListField("x", ListFieldKind.NUMBER, optional = false, range = -1.5..2.25, minCount = 0, maxCount = 0,
                unit = "", choices = emptyList()),
        ))
        val cases = listOf(
            """[{"x": 0, "mode": "b"}, {"x": 2.25, "mode": "a", "pts": [[0, 1]], "extra": 1}]""" to null,
            "[]" to null,
            """[{"x": 0, "mode": "a"}, {"x": 0, "mode": "a"}, {"x": 0, "mode": "a"}]""" to
                "alpha.marks: at most 2 marks",
            "[1]" to "alpha.marks[0]: mark must be an object",
            "[{}]" to "alpha.marks[0].mode: a or b expected",
            """[{"mode": "a"}]""" to "alpha.marks[0].x: number in -1.5 to 2.25 expected",
            """[{"x": 3, "mode": "a"}]""" to "alpha.marks[0].x: number in -1.5 to 2.25 expected",
            """[{"x": "1", "mode": "a"}]""" to "alpha.marks[0].x: number in -1.5 to 2.25 expected",
            """[{"x": 0}]""" to "alpha.marks[0].mode: a or b expected",
            """[{"x": 0, "mode": "c"}]""" to "alpha.marks[0].mode: a or b expected",
            """[{"x": 0, "mode": "a", "pts": [[0, 0], [1, 1]]}]""" to "alpha.marks[0].pts: 0 to 1 points expected",
            """[{"x": 0, "mode": "a", "pts": null}]""" to "alpha.marks[0].pts: 0 to 1 points expected",
            """[{"x": 0, "mode": "a", "pts": [[0, 2]]}]""" to
                "alpha.marks[0].pts[0]: point [x, y] in 0 to 1 px expected",
            """[{"x": 0, "mode": "a"}, {"x": 0, "mode": "a", "pts": [[0.5]]}]""" to
                "alpha.marks[1].pts[0]: point [x, y] in 0 to 1 px expected",
        )
        for ((text, want) in cases) {
            val v = Adjustments.fromJsonValue(org.json.JSONArray(text)) as List<*>
            val e = runCatching { ModuleValueCheck.checkList("alpha.marks", v, schema) }.exceptionOrNull()
            assertEquals(text, want, e?.message)
        }
        assertEquals(listOf("50", "-3", "-0.5", "2.25", "0.001"),
            listOf(50.0, -3.0, -0.5, 2.25, 0.001).map { ModuleValueCheck.boundText(it) })
        // The generated schema of the brush strokes
        val strokes = ModuleCatalog.LIST_SCHEMAS.getValue("dodge-burn.strokes")
        assertEquals(listOf(16, 5), listOf(strokes.maxItems, strokes.fields.size))
        assertEquals("strokes", strokes.nounPlural)
    }

    /**
     * Shared cases with a wrong kind and schalter_aus_zahl via [ModuleValueCheck.forImport]: same message as
     * engine and lab. The engine checks the kind against the value of the variant, the import against the kind of the parameter in the
     * catalog; both agree for all shared cases.
     */
    @Test
    fun importKindMessagesMatchEngineAndLab() {
        var checked = 0
        for (name in cases.keys()) {
            val c = cases.getJSONObject(name)
            val values = c.getJSONObject("moduleValues")
            val kindError = c.optString("error").takeIf { "type mismatch" in it }
            if (kindError == null && name != "schalter_aus_zahl") continue
            val messages = values.keys().asSequence().mapNotNull { k ->
                val v = Adjustments.fromJsonValue(values.get(k)) ?: return@mapNotNull "null"
                runCatching { ModuleValueCheck.forImport(k, v) }.exceptionOrNull()?.message
            }.toList()
            if (kindError == null) assertEquals(name, emptyList<String>(), messages)
            else assertEquals(name, kindError, messages.firstOrNull())
            checked++
        }
        assertTrue("Cases $checked", checked >= 3)
    }
}
