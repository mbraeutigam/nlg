package app.nlg.core.presets

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

/**
 * Families and order of the real pack (`assets/packs/index.json`). The expected values are those derived until
 * 2026-11-18 from the film names and the fixed color list; the lab export must deliver them as fields
 * (family, speed, variantOf, order, monochrome, defaultFilm) in exactly the same way.
 */
class PackFamiliesTest {
    private val index = JSONObject(File("src/main/assets/packs/index.json").readText())
    private val films by lazy { FilmLibrary.parseFilms(index) }

    @Test
    fun carouselOrder() {
        assertEquals(listOf(
            "standard", "warm400", "orange400", "saturated400", "cinemaday400", "bright400", "pale400", "green400",
            "teal400", "blue400", "neon400", "cinemanight400", "bwcool400", "bwneutral400", "bwwarm400",
        ), FilmFamilies.carousel(films).map { it.id })
    }

    @Test
    fun defaultFilm() {
        assertEquals("standard", FilmLibrary.parseDefaultFilm(index, films))
    }

    @Test
    fun familiesAndSpeeds() {
        val families = mapOf(
            "B&W Cool" to "bwcool", "Saturated" to "saturated", "Pale" to "pale", "B&W Neutral" to "bwneutral", "Green" to "green",
            "Bright" to "bright", "Orange" to "orange", "Blue" to "blue", "B&W Warm" to "bwwarm", "Warm" to "warm",
            "Neon" to "neon", "Teal" to "teal",
        )
        val expected = mutableMapOf<String, Pair<String, Int?>>("standard" to ("Standard" to null))
        for ((family, prefix) in families) for (s in SPEEDS) expected["$prefix$s"] = family to s
        for (s in SPEEDS) {
            expected["cinemaday$s"] = "Cinema Day" to s
            expected["cinemanight$s"] = "Cinema Night" to s
        }
        val actual = films.filter { it.variantOf == null }.associate { it.id to (it.family to it.speed) }
        assertEquals(expected, actual)
        // Members per family by speed
        assertEquals(SPEEDS.map { "cinemanight$it" }, FilmFamilies.members("cinemanight800", films).map { it.id })
        assertEquals(SPEEDS.map { "warm$it" }, FilmFamilies.members("warm100", films).map { it.id })
        assertEquals(listOf("standard"), FilmFamilies.members("standard", films).map { it.id })
    }

    @Test
    fun variants() {
        val expected = SPEEDS.associate { "cinemanight$it-halo" to "cinemanight$it" }
        assertEquals(expected, films.filter { it.variantOf != null }.associate { it.id to it.variantOf })
        for (v in expected.keys) assertNull(FilmFamilies.carousel(films).firstOrNull { it.id == v })
    }

    @Test
    fun monochromeBoundary() {
        val carousel = FilmFamilies.carousel(films)
        val first = carousel.indexOfFirst { it.monochrome }
        assertEquals("bwcool400", carousel[first].id)
        assertEquals(List(first) { false } + List(carousel.size - first) { true }, carousel.map { it.monochrome })
        val bw = setOf("B&W Cool", "B&W Neutral", "B&W Warm")
        for (f in films) assertEquals(f.id, f.variantOf == null && f.family in bw, f.monochrome)
        assertFalse(films.first { it.id == "standard" }.monochrome)
    }

    private companion object {
        val SPEEDS = listOf(100, 200, 400, 800)
    }
}
