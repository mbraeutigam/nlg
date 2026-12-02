package app.nlg.feature.gallery

import app.nlg.core.engine.RecipeSettings
import app.nlg.core.engine.Viewfinder.FilmSettings
import app.nlg.core.engine.get
import app.nlg.core.engine.with
import app.nlg.core.media.Recipe
import app.nlg.core.presets.RecipeV1
import org.junit.Assert.assertEquals
import org.json.JSONObject
import org.junit.Test
import java.util.Locale

/** Value list of the info view: despite format 3 the same rows as before (UI unchanged, Spec §5.9). */
class SettingsInfoTest {
    /** Earlier display: RecipeSettings.map (format 1) alphabetical, values with %.4g; frozen. */
    private fun before(s: FilmSettings): List<String> {
        val v = oldOrder(s)
        val keys = listOf("ev" to 1, "push" to 1, "contrast" to 1, "grain" to 1, "brightnessEv" to 1, "filtrationCc" to 3,
            "printerPoints" to 3, "halation" to 1, "adjacency" to 1, "shadows" to 1, "strength" to 1)
        val m = sortedMapOf<String, List<Float>>()
        var i = 0
        for ((k, n) in keys) {
            m[k] = v.copyOfRange(i, i + n).toList()
            i += n
        }
        m["lens"] = v.copyOfRange(i, v.size).toList()
        return m.map { (k, x) -> "$k  " + x.joinToString(", ") { String.format(Locale.ROOT, "%.4g", it) } }
    }

    @Test
    fun linesLookLikeBefore() {
        val distinct = fromOldOrder(FloatArray(RecipeV1.SETTING_NAMES.size) { it + 0.5f })
        for (s in listOf(FilmSettings(), distinct.copy(strength = 0.7f),
            FilmSettings(ev = 0.33f, filtrationCc = listOf(2f, -1f, 10.5f), bloom = 1.5f))) {
            // Only the frozen names from back then; new controls are additionally shown by the view
            // (partialAndUnknownSettings)
            val old = RecipeSettings.toNamed(s).filterKeys { it in RecipeV1.SETTING_NAMES.values }
            assertEquals(before(s), settingsInfoLines(old))
        }
    }

    /**
     * Values in the order of the table before Plan 4a, task 8 (= format 1, frozen in RecipeV1.SETTING_NAMES);
     * the engine order has followed the modules since then.
     */
    private fun oldOrder(s: FilmSettings): FloatArray = RecipeV1.SETTING_NAMES.values.map { s[it]!! }.toFloatArray()

    /** Counterpart to [oldOrder]. */
    private fun fromOldOrder(v: FloatArray): FilmSettings =
        RecipeV1.SETTING_NAMES.values.foldIndexed(FilmSettings()) { i, s, q -> s.with(q, v[i]) }

    @Test
    fun partialAndUnknownSettings() {
        assertEquals(emptyList<String>(), settingsInfoLines(emptyMap()))
        // Only exposure and one filtration value: filtration complete with defaults, no blocks
        assertEquals(listOf("ev  0.5000", "filtrationCc  0.000, 5.000, 0.000"),
            settingsInfoLines(mapOf("core.ev" to 0.5f, "core.filtration_cc_1" to 5f)))
        // Old recipe with 12 values in lens: the display also shows 12 values
        val twelve = RecipeV1.LENS_ORDER.take(12).associate { RecipeV1.SETTING_NAMES.getValue(it) to 0f }
        assertEquals("lens  " + List(12) { "0.000" }.joinToString(", "), settingsInfoLines(twelve).single())
        // Control without a former name under its qualified name
        assertEquals(listOf("ev  0.5000", "neu.regler  2.000"), settingsInfoLines(mapOf("core.ev" to 0.5f, "neu.regler" to 2f)))
    }

    /**
     * Unknown old controls (R53): an old recipe (format 1) with a key that RecipeV1.toV3 does not know puts
     * it under unknown.settings. The info view shows it again as before Plan 4a in the alphabetical list.
     */
    @Test
    fun unknownOldSettingsShown() {
        val r = Recipe.fromJson(JSONObject("""{"film": "warm400", "output": "neutral", "cctK": 5500,
            "settings": {"ev": [0.5], "zukunft": [1, 2]}}"""))
        assertEquals(mapOf("core.ev" to 0.5f), r.settings)
        assertEquals(listOf("ev  0.5000", "zukunft  1.000, 2.000"), settingsInfoLines(r.settings, r.unknown.settings))
        // Number, text and object of a newer app: numbers with %.4g, anything else as JSON text
        assertEquals(listOf("a.zahl  3.000", "b.text  \"x\"", "c.obj  {\"k\":1}"),
            settingsInfoLines(emptyMap(), mapOf("a.zahl" to 3.0, "b.text" to "x", "c.obj" to mapOf("k" to 1))))
    }
}
