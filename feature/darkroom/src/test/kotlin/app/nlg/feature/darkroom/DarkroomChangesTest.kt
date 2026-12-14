package app.nlg.feature.darkroom

import app.nlg.core.design.SceneLight
import app.nlg.core.engine.Viewfinder
import app.nlg.core.lookui.Look
import app.nlg.core.media.ExposurePose
import app.nlg.core.media.Recipe
import app.nlg.core.media.RecipeExposure
import app.nlg.core.presets.Adjustments
import app.nlg.core.presets.PluginSchema
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Deviations from the state at open: confirmation on leaving, dots on the tabs, "Bereich zurücksetzen" (reset section). */
class DarkroomChangesTest {
    private val look = Look("warm", "scan", SceneLight.AUTO, null, null, false)
    private val settings = Viewfinder.FilmSettings(ev = 0.3f, contrast = 1.2f)
    private val base = look to settings

    @Test
    fun nothingToDiscardBeforeTheFirstImage() {
        assertFalse(hasUnsavedChanges(null, look.copy(film = "other"), settings.copy(ev = 2f), null, null))
    }

    @Test
    fun unchangedLookIsSaved() {
        assertFalse(hasUnsavedChanges(base, look, settings, null, null))
        // rounding while baking does not count as a change
        assertFalse(hasUnsavedChanges(base, look, settings.copy(ev = 0.3f + 1e-4f), null, null))
    }

    @Test
    fun lookSettingsOrMultiChangesAreUnsaved() {
        assertTrue(hasUnsavedChanges(base, look.copy(film = "other"), settings, null, null))
        assertTrue(hasUnsavedChanges(base, look.copy(cross = true), settings, null, null))
        assertTrue(hasUnsavedChanges(base, look, settings.copy(ev = 1f), null, null))
        val m = MultiState(0f, ExposurePose(), 2)
        assertFalse(hasUnsavedChanges(base, look, settings, m, m))
        assertTrue(hasUnsavedChanges(base, look, settings, m.copy(balance = 0.5f), m))
    }

    @Test
    fun filmChangeKeepsModules() {
        val films = mapOf("warm" to mapOf("halation.radiusUm" to 1.0, "grain.size" to 2.0), "other" to mapOf("halation.radiusUm" to 1.0))
        val a = Adjustments(groups = mapOf("grain" to "other"), values = mapOf("halation.radiusUm" to 3.0, "grain.size" to 4.0),
            modules = listOf("verlauf2-weich"), moduleValues = mapOf("graduated.angleDeg" to 30.0))
        val fitted = fitAdjustments(look.copy(film = "other", adjustments = a), PluginSchema(emptyList(), emptyList(), emptyMap())) {
            films.getValue(it)
        }.adjustments
        // Group of the new film itself is dropped, baked values only for the film's plugins
        assertEquals(emptyMap<String, String>(), fitted.groups)
        assertEquals(mapOf("halation.radiusUm" to 3.0), fitted.values)
        assertEquals(a.modules, fitted.modules)
        assertEquals(a.moduleValues, fitted.moduleValues)
    }

    /** A multiple exposure also has further frames, but the effects of a series do not apply to it. */
    @Test
    fun onlyABurstIsASeries() {
        val photo = Recipe(look.toSpec())
        assertFalse(isSeries(photo))
        val burst = photo.copy(exposures = listOf(RecipeExposure("a.dng"), RecipeExposure("b.dng")))
        assertTrue(isSeries(burst))
        assertFalse(isSeries(burst.copy(look = look.copy(adjustments = Adjustments(modules = listOf("dreifach"))).toSpec())))
    }
}
