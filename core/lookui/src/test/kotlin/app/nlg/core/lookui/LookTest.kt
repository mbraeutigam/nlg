package app.nlg.core.lookui

import app.nlg.core.design.SceneLight
import app.nlg.core.presets.FilmLibrary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tests for [Look.withFilm]: output on a film change as in the Presets Factory. */
class LookTest {
    private fun film(id: String, outputs: List<String>, default: String, cross: List<String> = emptyList()) = FilmLibrary.Film(
        id = id, name = id, type = "", outputs = outputs, defaultOutput = default, balanceCctK = 5500.0,
        crossOutputs = cross, family = id, speed = null, variantOf = null, order = 0, monochrome = false,
    )

    private val look = Look("a", "scan.neutral", SceneLight.AUTO, null, null, cross = false)

    @Test
    fun withFilmTakesTheDefaultOutputEvenIfTheOldOneExists() {
        val cinema = film("cinema", listOf("scan.neutral", "print.cinema"), default = "print.cinema")
        val l = look.withFilm(cinema)
        assertEquals("cinema", l.film)
        assertEquals("print.cinema", l.output)
        assertFalse(l.cross)
    }

    @Test
    fun withFilmKeepsCrossWithTheFirstCrossOutput() {
        val slide = film("slide", listOf("projection"), default = "projection", cross = listOf("cross.a", "cross.b"))
        val l = look.copy(cross = true).withFilm(slide)
        assertTrue(l.cross)
        assertEquals("cross.a", l.output)
    }

    @Test
    fun withFilmDropsCrossWithoutCrossOutputs() {
        val bw = film("bw", listOf("paper"), default = "paper")
        val l = look.copy(cross = true).withFilm(bw)
        assertFalse(l.cross)
        assertEquals("paper", l.output)
    }

    @Test
    fun withFilmKeepsTheRestOfTheLook() {
        val l = look.copy(aging = "zimmer10", filter = "yellow").withFilm(film("b", listOf("scan"), default = "scan"))
        assertEquals("zimmer10", l.aging)
        assertEquals("yellow", l.filter)
    }
}
