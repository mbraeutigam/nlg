package app.nlg.feature.viewfinder

import app.nlg.core.design.SceneLight
import app.nlg.core.engine.RecipeSettings
import app.nlg.core.engine.Viewfinder
import app.nlg.core.presets.Adjustments
import app.nlg.core.presets.OutputKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Dice in the factory (docs/15 §11): tame ranges, only the chosen tab changes, exposure stays. */
class FactoryDiceTest {
    private val ch = FactoryDice.Choices(
        films = listOf("warm400", "green400", "bwneutral400"),
        outputs = { if (it == "bwneutral400") listOf("neutral", "baryta-glossy") else listOf("neutral", "print-glossy", "cinema") },
        crossOutputs = { if (it == "bwneutral400") emptyList() else listOf("lighttable") },
        outputKind = { OutputKind.of(when (it) { "neutral" -> "scan"; "cinema" -> "print"; "baryta-glossy" -> "paper"; else -> "projection" }) },
        filters = listOf("orange", "rot", "warm112"),
        agings = listOf("zimmer10", "dachboden20"),
        modules = listOf("aura135" to "optics", "verlauf2-weich" to "graduated", "balgen" to "leak", "selen" to "darkroom"),
        paperOnly = setOf("selen"),
    )
    private val film = Viewfinder.FilmSettings(ev = 0.7f, contrast = 1f, filtrationCc = listOf(0f, 10f, 20f), halation = 0f)
    private val start = FilmState.Snapshot("warm400", "neutral", SceneLight.AUTO, null, null, false,
        Adjustments(modules = listOf("doppel")), null, film)

    private fun rolls(n: Int = 300) = (0 until n).map { Random(it) }

    @Test
    fun filmIsAlwaysAnother() {
        for (r in rolls()) assertNotEquals("warm400", FactoryDice.film("warm400", ch, r))
    }

    @Test
    fun developStaysInRangeAndKeepsTheRest() {
        var crossed = 0
        for (r in rolls()) {
            val s = FactoryDice.develop(start, ch, r)
            assertTrue(s.settings!!.push in -0.5f..1f)
            assertTrue(s.output in (if (s.cross) listOf("lighttable") else ch.outputs("warm400")))
            if (s.cross) crossed++
            assertEquals(start.copy(output = s.output, cross = s.cross, settings = start.settings!!.copy(push = s.settings!!.push)), s)
        }
        assertTrue("Cross selten: $crossed", crossed in 10..60)
    }

    @Test
    fun effectsAtMostTwoKeepMultiAndNoPaperOnlyOnScan() {
        for (r in rolls()) {
            val s = FactoryDice.effects(start, ch, r)
            val mods = s.adjustments.modules
            assertTrue(mods.first() == "doppel")  // multiple exposure stays
            assertTrue(mods.size - 1 <= FactoryDice.MAX_EFFECTS)
            assertTrue("selen" !in mods)
            assertEquals(start.copy(aging = s.aging, adjustments = s.adjustments), s)
        }
    }

    @Test
    fun tuneIsTameAndKeepsExposure() {
        for (r in rolls()) {
            val s = FactoryDice.tune(film, film, OutputKind.SCAN, r)
            assertEquals(0.7f, s.ev)
            assertTrue(s.strength in FactoryDice.STRENGTH && s.contrast in FactoryDice.CONTRAST && s.shadows in FactoryDice.SHADOWS)
            s.filtrationCc.zip(film.filtrationCc).forEach { (a, b) -> assertTrue(kotlin.math.abs(a - b) <= FactoryDice.CC) }
            assertEquals(RecipeSettings.modules(film), RecipeSettings.modules(s))  // blocks untouched
        }
    }

    @Test
    fun modulesOnlyTouchModules() {
        var anyOn = 0
        for (r in rolls()) {
            val s = FactoryDice.modules(film, film, OutputKind.SCAN, r)
            assertEquals(RecipeSettings.withModules(film.copy(halation = s.halation, adjacency = s.adjacency),
                RecipeSettings.modules(s)), s)  // grain stays
            assertEquals(0f, s.paperTexture)  // only on paper
            assertTrue(s.lateralCa in 0f..8f && s.vignetteEv in 0f..1f && s.dust in 0f..0.4f)
            if (RecipeSettings.modules(s).values.any { it != 0f }) anyOn++
        }
        assertTrue(anyOn > 200)
    }
}
