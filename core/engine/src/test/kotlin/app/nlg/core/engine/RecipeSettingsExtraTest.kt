package app.nlg.core.engine

import app.nlg.core.engine.Viewfinder.FilmSettings
import org.junit.Assert.assertEquals
import org.junit.Assume
import org.junit.Test

/**
 * Controls without legacy.name end up in [FilmSettings.extra] after [FilmSettings.fromEngineArray]. Today every control has
 * a property; the test simulates such a control by packing and unpacking "dust.amount" like a control without a property
 * (the way gen_modules.py would then generate it).
 */
class RecipeSettingsExtraTest {
    private val name = "dust.amount"
    private val index = FilmSettingFields.indexOf(name)
    private val default = FilmSettingFields.DEFAULTS[index]

    private val codec = RecipeSettings.Codec(
        pack = { s -> s.toEngineArray().also { it[index] = s.extra[name] ?: default } },
        unpack = { v ->
            val s = FilmSettings.fromEngineArray(v).with(name, default)
            if (v[index] == default) s else s.copy(extra = s.extra + (name to v[index]))
        },
    )

    @Test
    fun fromNamedKeepsKnobWithoutProperty() {
        val s = RecipeSettings.fromNamed(mapOf(name to 0.5f, "zukunft.regler" to 2f), codec)
        assertEquals(mapOf(name to 0.5f, "zukunft.regler" to 2f), s.extra)
        assertEquals(0.5f, codec.pack(s)[index])
    }

    @Test
    fun withModulesSetsAndResetsKnobWithoutProperty() {
        val base = FilmSettings(ev = 0.7f)
        val set = RecipeSettings.withModules(base, mapOf(name to 0.5f, "zukunft.regler" to 2f), codec)
        assertEquals(mapOf(name to 0.5f, "zukunft.regler" to 2f), set.extra)
        assertEquals(0.5f, codec.pack(set)[index])
        // back to the base (like withModulesOf): the value falls back to the default and out of extra
        val reset = RecipeSettings.withModules(set, mapOf(name to default), codec)
        assertEquals(mapOf("zukunft.regler" to 2f), reset.extra)
        assertEquals(default, codec.pack(reset)[index])
    }

    /**
     * Without a test seam: real controls without a property (name in [FilmSettingFields.NAMES] with a dot) via [Codec.ENGINE].
     * Today there is none, the test is skipped; with a module without legacy (probe module) it runs.
     */
    @Test
    fun engineCodecKeepsKnobsWithoutProperty() {
        val names = FilmSettingFields.QUALIFIED.filterIndexed { i, _ -> '.' in FilmSettingFields.NAMES[i] }
        Assume.assumeTrue("no control without a property", names.isNotEmpty())
        val base = FilmSettings(ev = 0.7f)
        for (n in names) {
            val i = FilmSettingFields.indexOf(n)
            val def = FilmSettingFields.DEFAULTS[i]
            val x = def + 0.25f
            val s = RecipeSettings.fromNamed(mapOf(n to x))
            assertEquals(n, mapOf(n to x), s.extra)
            assertEquals(n, x, s.toEngineArray()[i], 0f)
            assertEquals(n, s, RecipeSettings.fromNamed(RecipeSettings.toNamed(s)))
            val set = RecipeSettings.withModules(base, mapOf(n to x))
            assertEquals(n, mapOf(n to x), set.extra)
            assertEquals(n, x, set.toEngineArray()[i], 0f)
            assertEquals(n, 0.7f, set.ev, 0f)
            // back to the default: the name falls out of extra, the look equals the base again
            val reset = RecipeSettings.withModules(set, mapOf(n to def))
            assertEquals(n, emptyMap<String, Float>(), reset.extra)
            assertEquals(n, def, reset.toEngineArray()[i], 0f)
            assertEquals(n, base, reset)
        }
        // all at once
        val all = RecipeSettings.fromNamed(
            names.associateWith { FilmSettingFields.DEFAULTS[FilmSettingFields.indexOf(it)] + 0.5f },
        )
        assertEquals(names.toSet(), all.extra.keys)
        assertEquals(all, RecipeSettings.fromNamed(RecipeSettings.toNamed(all)))
    }
}
