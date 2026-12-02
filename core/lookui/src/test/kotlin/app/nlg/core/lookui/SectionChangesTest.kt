package app.nlg.core.lookui

import app.nlg.core.design.SceneLight
import app.nlg.core.engine.Viewfinder
import app.nlg.core.presets.Adjustments
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Dots on the tabs and "Bereich zurücksetzen" (reset section), shared by the factory and the darkroom. */
class SectionChangesTest {
    private val look = Look("warm", "scan", SceneLight.AUTO, null, null, false)
    private val settings = Viewfinder.FilmSettings(ev = 0.3f, contrast = 1.2f)

    @Test
    fun sectionDotFollowsTheChangedValues() {
        val l = look.copy(film = "other")
        assertTrue(lookSectionChanged(LookSection.FILM, l, settings, look, settings))
        assertFalse(lookSectionChanged(LookSection.LIGHT, l, settings, look, settings))
        assertTrue(lookSectionChanged(LookSection.DEVELOP, look, settings.copy(push = 1f), look, settings))
        assertFalse(lookSectionChanged(LookSection.TUNE, look, settings.copy(push = 1f), look, settings))
        assertTrue(lookSectionChanged(LookSection.TUNE, look, settings.copy(ev = 1f), look, settings))
    }

    @Test
    fun resetSectionKeepsTheOtherSections() {
        val d = Viewfinder.FilmSettings()
        val (nl, ns) = resetLookSection(LookSection.DEVELOP, look.copy(cross = true), settings.copy(push = 1f, ev = 1f),
            look, settings, d)
        assertEquals(look, nl)
        assertEquals(settings.copy(ev = 1f), ns)
        // Film: brightness and shadows keep the current values
        val (fl, fs) = resetLookSection(LookSection.FILM, look.copy(film = "other"), settings.copy(ev = 1f, shadows = 0.2f),
            look, settings, d)
        assertEquals(look, fl)
        assertEquals(settings.copy(ev = 1f, shadows = 0.2f), fs)
    }

    /**
     * Selectable standard modules (play keys as from standardEffectKeys): their values count for the dot on the tab
     * "Effekte" (effects) and come back on reset from open; other values (brush strokes, tab Foto) stay.
     */
    @Test
    fun effectsSectionCoversStandardModuleValues() {
        val keys = setOf("wahl-plugin.menge", "wahl-plugin.art")
        val strokes = listOf(mapOf("x" to 0.5))
        val bl = look.copy(adjustments = Adjustments(modules = listOf("wahl"), moduleValues = mapOf("wahl-plugin.menge" to 0.25)))
        val l = bl.copy(adjustments = bl.adjustments.copy(moduleValues = mapOf("wahl-plugin.menge" to 0.9,
            "wahl-plugin.art" to "hart", "dodge-burn.strokes" to strokes)))
        assertTrue(lookSectionChanged(LookSection.EFFECTS, l, settings, bl, settings, keys))
        // only brush strokes changed: no dot on "Effekte" (effects)
        val onlyStrokes = bl.copy(adjustments = bl.adjustments.copy(moduleValues = bl.adjustments.moduleValues +
            ("dodge-burn.strokes" to strokes)))
        assertFalse(lookSectionChanged(LookSection.EFFECTS, onlyStrokes, settings, bl, settings, keys))
        val (rl, _) = resetLookSection(LookSection.EFFECTS, l, settings, bl, settings, Viewfinder.FilmSettings(), keys)
        assertEquals(mapOf("wahl-plugin.menge" to 0.25, "dodge-burn.strokes" to strokes), rl.adjustments.moduleValues)
        assertEquals(listOf("wahl"), rl.adjustments.modules)
        assertFalse(lookSectionChanged(LookSection.EFFECTS, rl, settings, bl, settings, keys))
    }
}
