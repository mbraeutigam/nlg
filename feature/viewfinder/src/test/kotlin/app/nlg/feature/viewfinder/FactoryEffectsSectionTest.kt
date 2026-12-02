package app.nlg.feature.viewfinder

import app.nlg.core.design.SceneLight
import app.nlg.core.engine.Viewfinder
import app.nlg.core.lookui.LookSection
import app.nlg.core.presets.Adjustments
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tab "Effekte" (effects) of the factory with selectable standard modules (play keys as from standardEffectKeys): dot on the
 * tab and "Bereich zurücksetzen" (reset section) capture their values, other values (brush strokes) stay untouched.
 */
class FactoryEffectsSectionTest {
    private val keys = setOf("wahl-plugin.menge", "wahl-plugin.art")
    private val strokes = listOf(mapOf("x" to 0.5))

    private fun snap(a: Adjustments) = FilmState.Snapshot("warm", "scan", SceneLight.AUTO, null, null, false, a, null,
        Viewfinder.FilmSettings())

    @Test
    fun effectsSectionCoversStandardModuleValues() {
        val base = snap(Adjustments(modules = listOf("wahl"), moduleValues = mapOf("wahl-plugin.menge" to 0.25)))
        val cur = snap(Adjustments(modules = listOf("wahl"), moduleValues = mapOf("wahl-plugin.menge" to 0.9,
            "wahl-plugin.art" to "hart", "dodge-burn.strokes" to strokes)))
        assertTrue(sectionChanged(LookSection.EFFECTS, cur, base, keys))
        val onlyStrokes = snap(base.adjustments.copy(moduleValues = base.adjustments.moduleValues + ("dodge-burn.strokes" to strokes)))
        assertFalse(sectionChanged(LookSection.EFFECTS, onlyStrokes, base, keys))
        val reset = resetSection(LookSection.EFFECTS, cur, base, null, keys)
        assertEquals(mapOf("wahl-plugin.menge" to 0.25, "dodge-burn.strokes" to strokes), reset.adjustments.moduleValues)
        assertFalse(sectionChanged(LookSection.EFFECTS, reset, base, keys))
    }
}
