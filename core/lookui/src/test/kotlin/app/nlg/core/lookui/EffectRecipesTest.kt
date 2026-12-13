package app.nlg.core.lookui

import app.nlg.core.design.SceneLight
import app.nlg.core.engine.Viewfinder
import app.nlg.core.engine.get
import app.nlg.core.engine.with
import app.nlg.core.presets.Adjustments
import app.nlg.core.presets.EffectStack
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Switching effect recipes on, over and off (docs/51 §3.3). */
class EffectRecipesTest {
    private val stacks = EffectStack.STARTERS.map { EffectStack.fromJson(JSONObject(File("../presets/src/main/assets/effects/$it.json").readText())) }
    private fun stack(id: String) = stacks.single { it.id == id }

    /** Film with start values of its own for borrowed controls, as Neon has them. */
    private val film = Viewfinder.FilmSettings(halation = 0f, splitShadow = 0.7f, splitShadowHue = 250f, bloom = 0.15f, matte = 0.6f)
    private val look = Look("neon400", "neutral", SceneLight.AUTO, null, null, false)

    @Test
    fun offReturnsToTheFilm() {
        for (e in stacks) {
            val (l, s) = withEffects(look, film, film, null, e, mono = false)
            assertFalse(e.id, sameLookSettings(s, film) && l == look)
            assertFalse(e.id, effectsDiffer(l, s, film, e, mono = false))
            assertEquals(e.label(), shownEffects(l, s, film, e.label()))
            val (back, off) = withoutEffects(l, s, film, e.label())
            assertEquals(e.id, look, back)
            assertTrue(e.id, sameLookSettings(film, off))
            assertNull(e.id, shownEffects(back, off, film, e.label()))
        }
    }

    /** Own tone values, dodging and multiple exposure are no effects: they stay with a recipe on and off. */
    @Test
    fun onlyEffectsAndBorrowedValuesChange() {
        val own = film.copy(ev = 0.5f, shadows = 0.2f, filtrationCc = listOf(1f, 2f, 3f), strength = 0.8f)
        val start = look.copy(filter = "gelb", aging = "zimmer10", adjustments = Adjustments(modules = listOf("himmel-nachbelichten", "doppel", "flou1")))
        val e = stack("toy_camera")
        val (l, s) = withEffects(start, own.with("cyanotype.amount", 1f), film, null, e, mono = false)
        assertEquals(listOf("himmel-nachbelichten", "doppel", "rueckwand"), l.adjustments.modules)
        assertNull(l.filter)
        assertNull(l.aging)
        assertEquals(0f, s["cyanotype.amount"])
        assertEquals(1.2f, s.vignetteEv)
        val (back, off) = withoutEffects(l, s, film, e.label())
        assertEquals(listOf("himmel-nachbelichten", "doppel"), back.adjustments.modules)
        assertTrue(sameLookSettings(own, off))
    }

    @Test
    fun recipesReplaceEachOther() {
        var l = look
        var s = film
        var label = stacks.last().label()
        for (e in stacks + stacks.reversed()) {
            withEffects(l, s, film, label, e, mono = true).let { l = it.first; s = it.second }
            label = e.label()
            val (pl, ps) = withEffects(look, film, film, null, e, mono = true)
            assertEquals(e.id, pl, l)
            assertTrue(e.id, sameLookSettings(ps, s))
        }
    }

    @Test
    fun changedByHand() {
        val e = stack("rainy_slides")
        val (l, s) = withEffects(look, film, film, null, e, mono = false)
        assertTrue(effectsDiffer(l, s.with("dust.amount", 0.8f), film, e, mono = false))
        assertTrue(effectsDiffer(l.copy(filter = "gelb"), s, film, e, mono = false))
        assertFalse("tone is no effect", effectsDiffer(l, s.copy(ev = 1f), film, e, mono = false))
        assertNotNull(shownEffects(l, s.with("dust.amount", 0f), film, e.label()))
    }

    /** A film change keeps the borrowed values of the recipe; switching off then gives the values of the new film. */
    @Test
    fun borrowedValuesStayOnAnotherFilm() {
        val e = stack("day_for_night")
        val (l, s) = withEffects(look, film, film, null, e, mono = false)
        val other = Viewfinder.FilmSettings(halation = 1f, bloom = 0.05f)
        val moved = handOverEffects(s, other, mono = false, borrowed = e.borrowed)
        assertFalse(effectsDiffer(l, moved, other, e, mono = false))
        assertEquals(1f, moved.halation)
        assertTrue(sameLookSettings(other, withoutEffects(l, moved, other, e.label()).second))
    }
}
