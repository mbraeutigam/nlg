package app.nlg.core.presets

import app.nlg.core.presets.gen.ModuleCatalog
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Table module → layer (docs/51 §2.3, §9 package 1). */
class EffectLayerTest {
    @Test
    fun everyModuleHasExactlyOneLayer() {
        for (id in ModuleCatalog.MODULES.map { it.id })
            assertEquals("$id: layers", 1, EffectLayer.TABLE.values.count { id in it })
        // The lab-only modules are in the table too, and it names nothing that does not exist
        val dirs = File("../../modules").listFiles { f -> File(f, "module.yaml").isFile }!!.map { it.name }.toSet() + "core"
        assertEquals(dirs, EffectLayer.TABLE.values.flatten().toSet())
        assertEquals(dirs.size, EffectLayer.TABLE.values.sumOf { it.size })
    }

    /** An effect is off for every film: no start value of a film belongs to the effects layer. */
    @Test
    fun noFilmStartValueIsAnEffect() {
        val films = File("src/main/assets/packs/films").listFiles { f -> File(f, "film.json").isFile }!!
        assertTrue(films.size > 30)
        for (f in films) {
            val defaults = JSONObject(File(f, "film.json").readText()).getJSONObject("defaults")
            for (k in defaults.keys()) assertFalse("${f.name}: $k", EffectLayer.isEffect(k))
        }
    }
}
