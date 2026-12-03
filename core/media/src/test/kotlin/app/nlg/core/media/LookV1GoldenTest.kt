package app.nlg.core.media

import app.nlg.core.engine.RecipeSettings
import app.nlg.core.presets.LookFile
import app.nlg.core.presets.PluginSchema
import app.nlg.core.presets.PresetShare
import app.nlg.core.presets.UserPreset
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Baseline before recipe format /3 (Plan 4a, task 1): real legacy files (recipes, XMP recipe, own and
 * shared presets) under look_v1 and their resolved engine inputs as a snapshot under look_v1/expected. The
 * engine renders the golden group look_files from the same snapshots (engine/tests/test_golden.cpp).
 *
 * If a snapshot is missing, the test writes it and fails ("recorded, please review"); otherwise it compares
 * exactly (numbers bit-identical, controls by name, never by position).
 */
class LookV1GoldenTest {
    private val dir = File(System.getProperty("user.dir"), "src/test/resources/look_v1")

    @Test
    fun resolvesLikeBefore() {
        val files = dir.listFiles { f -> f.isFile && (f.extension == "json" || f.extension == "txt") }.orEmpty()
            .sortedBy { it.name }
        assertEquals(files.joinToString { it.name }, 24, files.size)
        val recorded = mutableListOf<String>()
        val diffs = mutableListOf<String>()
        for (f in files) {
            val actual = resolve(f)
            val expected = File(dir, "expected/${f.nameWithoutExtension}.resolved.json")
            if (!expected.exists()) {
                expected.parentFile.mkdirs()
                expected.writeText(actual)
                recorded += expected.name
            } else {
                diffs += ResolvedLook.diff(JSONObject(expected.readText()), JSONObject(actual), f.name)
            }
        }
        if (recorded.isNotEmpty()) fail("recorded, please review: ${recorded.joinToString()}")
        if (diffs.isNotEmpty()) fail(diffs.joinToString("\n"))
    }

    /** Resolved engine inputs of a legacy file, as the app reads them today. */
    private fun resolve(f: File): String {
        val text = f.readText()
        return when {
            f.name.startsWith("recipe_") || f.name.startsWith("xmp_") -> {
                val r = Recipe.fromJson(JSONObject(text))
                ResolvedLook.of(r, RecipeSettings.fromNamed(r.settings), r.extra + unknownSettings(r.unknown))
            }
            f.name.startsWith("userpreset_") -> preset(UserPreset.fromJson(JSONObject(text)))
            f.name == "share_qr.txt" -> preset(PresetShare.fromQr(text.trim(), catalog, id = "u-qr"))
            f.name.startsWith("share_") -> preset(PresetShare.fromJson(JSONObject(text), catalog, id = "u-share", createdAt = 0L))
            else -> error("unknown legacy file ${f.name}")
        }
    }

    private fun preset(p: UserPreset): String =
        ResolvedLook.of(p, LookValues.settingsOf(p), unknownSettings(p.unknown))

    /**
     * Controls that the app does not know; recipe and own preset write them back unchanged. In the snapshot
     * they appear as "settings.<old name>" with float values, as before format 3 (format 1 read controls as float); an
     * unknown name from format 1 is called the same after the migration as before. Shared presets used to omit them.
     */
    private fun unknownSettings(u: LookFile.Unknown): Map<String, Any?> =
        u.settings.map { (k, v) -> "settings.$k" to asFloats(v) }.toMap()

    /** Numbers (also in lists) as float like in format 1; everything else unchanged. */
    private fun asFloats(v: Any?): Any? = when (v) {
        is Number -> v.toFloat()
        is List<*> -> v.map(::asFloats)
        else -> v
    }

    /** Catalog as in PresetShareTest, with the films, filters and blocks of the engine's test packs. */
    private val catalog = object : PresetShare.Catalog {
        private val color = listOf("neutral", "cinema", "print-glossy", "print-silk", "baryta-glossy")
        override fun hasFilm(id: String) = id in setOf("warm400", "cinemanight400", "teal100", "bwneutral400", "standard")
        override fun outputsOf(film: String) = when (film) {
            "teal100" -> listOf("lighttable")
            "bwneutral400" -> listOf("neutral", "baryta-glossy", "baryta-matte")
            "standard" -> listOf("farbtreu")
            else -> color
        }
        override fun crossOutputsOf(film: String) = when (film) {
            "teal100" -> color
            "warm400", "cinemanight400" -> listOf("lighttable")
            else -> emptyList()
        }
        override fun hasFilter(id: String) = id in setOf("blau", "dunkelrot", "gelb", "grau-nd8", "gruen", "kalt131",
            "orange", "rot", "warm112")
        override fun hasAging(id: String) = id in setOf("dachboden20", "handschuhfach3", "kuehlschrank10", "zimmer10")
        override fun hasModule(id: String) = id in setOf("verlauf2-weich", "rueckwand", "aura135", "patina35", "selen",
            "sabattier-film", "sabattier-papier")
        override fun bakeParam(key: String) = BAKE[key]
        override fun isMixable(group: String) = group in setOf("halation", "sharpness", "grain", "reciprocity")
    }

    private companion object {
        /** Baked values as in the schema (device "bake"). */
        val BAKE = listOf(
            PluginSchema.Param("halation", "radiusUm", "number", "basic", PluginSchema.Device.Bake, range = 10f..1000f),
            PluginSchema.Param("adjacency", "amount.red", "number", "basic", PluginSchema.Device.Bake, range = 0f..2f),
            PluginSchema.Param("adjacency", "radiusUm.red", "number", "basic", PluginSchema.Device.Bake, range = 1f..200f),
            PluginSchema.Param("grain", "sizeFactor", "number", "basic", PluginSchema.Device.Bake, range = 0.25f..4f),
            PluginSchema.Param("grain", "animatePreview", "bool", "basic", PluginSchema.Device.Bake),
        ).associateBy { it.key }
    }
}
