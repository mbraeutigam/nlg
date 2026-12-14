package app.nlg.feature.viewfinder

import app.nlg.core.engine.Viewfinder
import app.nlg.core.engine.get
import app.nlg.core.engine.with
import app.nlg.core.presets.Adjustments
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Preset bar with effects (docs/51 §3.1): the look that is baked in advance, and controls moved during the baking. */
class BarEffectsTest {
    private val plain = FilmSelection("warm400", "neutral", null, emptyList(), null, false)

    @Test
    fun withoutEffectsTheLookIsThePlainFilm() {
        assertEquals(plain, barSelection(plain, null, null, Adjustments()))
        // Work on one picture, multiple exposure and the film's own adjustments do not go to another film
        assertEquals(plain, barSelection(plain, null, null, Adjustments(groups = mapOf("grain" to "cool500"), modules = listOf("doppel"),
            moduleValues = mapOf("dodge-burn.strokes" to listOf(mapOf("x" to 0.5))))))
    }

    @Test
    fun filterAgeingAndBlocksOfTheEffectsStay() {
        val look = barSelection(plain, "gelb", "zimmer10", Adjustments(modules = listOf("doppel", "light_leak"),
            moduleValues = mapOf("light-leak.strength_ev" to 2.0)))
        assertEquals(listOf("gelb"), look.filters)
        assertEquals("zimmer10", look.aging)
        assertEquals(listOf("light_leak"), look.adjustments.modules)
        assertEquals(plain.film to plain.output, look.film to look.output)
        assertTrue(look.userPreset == null && look.cctK == null && !look.cross)
    }

    @Test
    fun onlyControlsMovedDuringTheBakingGoToTheNewFilm() {
        val old = Viewfinder.FilmSettings(push = 1f, contrast = 1.2f)
        val film = Viewfinder.FilmSettings(contrast = 0.9f, grain = 0.8f)
        val moved = movedControls(old, old.copy(ev = 1f).with("vignette.ev", 0.5f))
        assertEquals(setOf("core.ev", "vignette.ev"), moved.keys)
        val s = withMoved(film, moved)
        assertEquals(film.copy(ev = 1f), s.with("vignette.ev", film["vignette.ev"]!!))
        assertEquals(0.5f, s["vignette.ev"])
        assertEquals(film, withMoved(film, emptyMap()))
    }
}
