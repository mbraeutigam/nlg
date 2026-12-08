package app.nlg.core.presets

import app.nlg.core.engine.FilmSettingFields
import app.nlg.core.engine.RecipeSettings
import app.nlg.core.presets.gen.ModuleCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Checks that [UserPresets] saves atomically, returns the latest state and leaves no temp files behind. */
class UserPresetsTest {
    @Test
    fun saveWritesFileAndLeavesNoTemp() {
        val dir = Files.createTempDirectory("presets").toFile()
        try {
            val store = UserPresets(dir)
            val p = UserPreset(id = "u-1", name = "Eins", film = "warm400", output = "neutral")
            store.save(p)
            store.save(p.copy(name = "Zwei"))
            assertEquals(listOf(p.copy(name = "Zwei")), store.all())
            assertEquals(p.copy(name = "Zwei"), store.get("u-1"))
            assertFalse(File(dir, "u-1.json.tmp").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    /** The cached list follows save and delete. */
    @Test
    fun cachedListFollowsWrites() {
        val dir = Files.createTempDirectory("presets").toFile()
        try {
            val store = UserPresets(dir)
            assertEquals(emptyList<UserPreset>(), store.all())
            val p = UserPreset(id = "u-1", name = "Eins", film = "warm400", output = "neutral", order = 3)
            store.save(p)
            assertEquals(listOf(p), store.all())
            assertEquals(2, store.frontOrder())
            store.delete(p.id)
            assertEquals(emptyList<UserPreset>(), store.all())
        } finally {
            dir.deleteRecursively()
        }
    }

    /**
     * Stored values outside the catalog range (e.g. a name that this version now knows as a control) are clamped
     * when read, values in range stay unchanged.
     */
    @Test
    fun readClampsStoredValuesToRange() {
        val p = UserPreset(id = "u-3", name = "Drei", film = "warm400", output = "neutral",
            settings = mapOf("core.ev" to 0.33f, "core.brightness_ev" to -0.3f))
        assertEquals(p, UserPreset.fromJson(p.toJson()))
        val o = p.toJson()
        o.getJSONObject("settings").put("core.ev", 1e6).put("multi_exposure.ev_each", 1e9)
        val back = UserPreset.fromJson(o)
        assertEquals(ModuleCatalog.param("core.ev")!!.range!!.endInclusive.toFloat(), back.settings["core.ev"])
        assertEquals(-0.3f, back.settings["core.brightness_ev"])
        assertEquals(ModuleCatalog.param("multi_exposure.ev_each")!!.range!!.endInclusive,
            back.adjustments.moduleValues["multi-exposure.evEach"])
    }

    /**
     * Controls without a property (name in [FilmSettingFields.NAMES] with a dot, module without legacy) survive the path
     * [UserPreset] → JSON → [UserPreset] and then end up in FilmSettings.extra. Today there is no such
     * control, the test is skipped; with a module without legacy (probe module) it runs.
     */
    @Test
    fun knobsWithoutPropertyRoundTrip() {
        val names = FilmSettingFields.QUALIFIED.filterIndexed { i, _ -> '.' in FilmSettingFields.NAMES[i] }
        Assume.assumeTrue("no control without a property", names.isNotEmpty())
        // a value away from the default, inside the range of the control (halfway to an end of the range)
        val settings = names.associateWith { n ->
            val d = FilmSettingFields.DEFAULTS[FilmSettingFields.indexOf(n)]
            val r = app.nlg.core.presets.gen.ModuleCatalog.param(n)?.range
            when {
                r == null -> d + 0.25f
                d < r.endInclusive -> ((d + r.endInclusive.toFloat()) / 2f)
                else -> ((d + r.start.toFloat()) / 2f)
            }
        }
        val p = UserPreset(id = "u-2", name = "Ohne Eigenschaft", film = "warm400", output = "neutral",
            settings = mapOf("core.ev" to 0.5f) + settings)
        val back = UserPreset.fromJson(p.toJson())
        assertEquals(p, back)
        assertEquals(settings, back.settings - "core.ev")
        assertEquals(settings, RecipeSettings.fromNamed(back.settings).extra)
    }
}
