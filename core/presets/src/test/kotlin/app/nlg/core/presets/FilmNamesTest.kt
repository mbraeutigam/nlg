package app.nlg.core.presets

import org.junit.Assert.assertEquals
import org.junit.Test

class FilmNamesTest {
    private fun film(name: String, family: String) = FilmLibrary.Film(
        id = "x", name = name, type = "", outputs = emptyList(), defaultOutput = "", balanceCctK = 5500.0,
        family = family, speed = null, variantOf = null, order = 0, monochrome = false,
    )

    private val german = mapOf(R.string.film_family_cinema_night to "Kino Nacht", R.string.film_variant_glow to "Glühen")

    @Test
    fun translatesFamilyAndVariantButKeepsPackName() {
        val f = FilmNames.localize(listOf(film("Cinema Night 800 Glow", "Cinema Night"))) { german[it] ?: "?" }.single()
        assertEquals("Kino Nacht 800 Glühen", f.name)
        assertEquals("Kino Nacht", f.family)
        assertEquals("Cinema Night 800 Glow", f.packName)
    }

    @Test
    fun unknownFamilyStaysAsInThePack() {
        val f = FilmNames.localize(listOf(film("Standard", "Standard"))) { german[it] ?: "?" }.single()
        assertEquals("Standard", f.name)
    }
}
