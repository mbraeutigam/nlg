package app.nlg.core.presets

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Families, variants and order of the preset bar from the fields of `index.json` (synthetic pack). */
class FilmFamiliesTest {
    private fun film(id: String, family: String, speed: Int?, order: Int, variantOf: String? = null, bw: Boolean = false) =
        JSONObject().put("id", id).put("name", id).put("type", if (bw) "bw" else "color-negative")
            .put("outputs", JSONArray().put("nlg.output.scan")).put("defaultOutput", "nlg.output.scan")
            .put("family", family).put("speed", speed ?: JSONObject.NULL).put("variantOf", variantOf ?: JSONObject.NULL)
            .put("order", order).put("monochrome", bw)

    // Order in the pack deliberately alphabetical; the bar follows "order" alone
    private val index = JSONObject().put("defaultFilm", "plain").put("films", JSONArray(listOf(
        film("bwcool100", "S/W kühl", 100, 20, bw = true), film("bwcool400", "S/W kühl", 400, 20, bw = true),
        film("orange200", "Orange", 200, 2), film("orange400", "Orange", 400, 2),
        film("cinemaday200", "Kino Tag", 200, 3), film("cinemaday400", "Kino Tag", 400, 3),
        film("cinemanight400-halo", "Kino Nacht", 400, 9, variantOf = "cinemanight400"),
        film("cinemanight800-halo", "Kino Nacht", 800, 9, variantOf = "cinemanight800"),
        film("cinemanight400", "Kino Nacht", 400, 9), film("cinemanight800", "Kino Nacht", 800, 9),
        film("plain", "Plain", null, 0),
        film("warm200", "Warm", 200, 1), film("warm800", "Warm", 800, 1), film("warm100", "Warm", 100, 1),
        film("teal100", "Malachit", 100, 5),
    )))
    private val films = FilmLibrary.parseFilms(index)

    @Test
    fun carouselShowsRememberedMemberOfItsFamilyOnly() {
        val entry = films.first { it.id == "orange400" }
        assertEquals("orange200", FilmFamilies.shownMember(entry, "orange200", films).id)
        assertEquals("orange400", FilmFamilies.shownMember(entry, null, films).id)
        assertEquals("orange400", FilmFamilies.shownMember(entry, "warm200", films).id)
        assertEquals("orange400", FilmFamilies.shownMember(entry, "deleted", films).id)
    }

    @Test
    fun oneEntryPerSimulationInPackOrder() {
        val c = FilmFamilies.carousel(films).map { it.id }
        assertEquals(listOf("plain", "warm200", "orange400", "cinemaday400", "teal100", "cinemanight400", "bwcool400"), c)
    }

    @Test
    fun familiesAndVariants() {
        assertEquals(listOf("warm100", "warm200", "warm800"), FilmFamilies.members("warm800", films).map { it.id })
        assertEquals(listOf("cinemanight400", "cinemanight800"), FilmFamilies.members("cinemanight800", films).map { it.id })
        assertEquals(listOf("cinemaday200", "cinemaday400"), FilmFamilies.members("cinemaday200", films).map { it.id })
        assertEquals(listOf("cinemanight400-halo"), FilmFamilies.members("cinemanight400-halo", films).map { it.id })
        assertEquals("cinemanight400", FilmFamilies.baseOf("cinemanight400-halo", films)?.id)
        assertNull(FilmFamilies.baseOf("cinemanight400", films))
        assertEquals(listOf("plain"), FilmFamilies.members("plain", films).map { it.id })
    }

    @Test
    fun readsFields() {
        val halo = films.first { it.id == "cinemanight400-halo" }
        assertEquals("Kino Nacht", halo.family)
        assertEquals("cinemanight400", halo.variantOf)
        assertNull(films.first { it.id == "plain" }.speed)
        assertTrue(films.first { it.id == "bwcool100" }.monochrome)
        assertEquals("plain", FilmLibrary.parseDefaultFilm(index, films))
    }

    @Test
    fun missingFieldFailsClearly() {
        val old = JSONObject(index.toString())
        old.getJSONArray("films").getJSONObject(2).remove("order")
        val e = runCatching { FilmLibrary.parseFilms(old) }.exceptionOrNull()
        assertTrue("$e", e is IllegalStateException && "orange200" in e.message!! && "order" in e.message!!)
        val noDefault = JSONObject(index.toString()).apply { remove("defaultFilm") }
        assertTrue(runCatching { FilmLibrary.parseDefaultFilm(noDefault, films) }.exceptionOrNull() is IllegalStateException)
        val unknown = JSONObject(index.toString()).put("defaultFilm", "nope")
        assertTrue(runCatching { FilmLibrary.parseDefaultFilm(unknown, films) }.exceptionOrNull() is IllegalStateException)
    }

    @Test
    fun speedStepMovesAlongTheFamilyAndStopsAtTheEnds() {  // ISO gesture (docs/17 §3.1)
        assertEquals("warm200", FilmFamilies.speedStep("warm100", 1, films)?.id)
        assertEquals("warm800", FilmFamilies.speedStep("warm100", 2, films)?.id)
        assertEquals("warm800", FilmFamilies.speedStep("warm200", 5, films)?.id)
        assertEquals("warm100", FilmFamilies.speedStep("warm800", -9, films)?.id)
        assertEquals("teal100", FilmFamilies.speedStep("teal100", 1, films)?.id)  // only one step
        assertNull(FilmFamilies.speedStep("gibtsnicht", 1, films))
    }

    @Test
    fun speedStepKeepsAVariant() {
        assertEquals(listOf("cinemanight400-halo", "cinemanight800-halo"),
            FilmFamilies.speedLadder("cinemanight400-halo", films).map { it.id })
        assertEquals("cinemanight800-halo", FilmFamilies.speedStep("cinemanight400-halo", 1, films)?.id)
        assertEquals(listOf("cinemanight400", "cinemanight800"), FilmFamilies.speedLadder("cinemanight800", films).map { it.id })
    }
}
