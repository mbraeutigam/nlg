package app.nlg.core.presets

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class FilmIdsTest {
    @Test
    fun oldSpeedsMapToNearestCurrentFilm() {
        assertEquals("warm200", FilmIds.current("sienna160"))
        assertEquals("orange400", FilmIds.current("amber400"))
        assertEquals("cinemaday200", FilmIds.current("kinema250d"))
        assertEquals("cinemanight400-halo", FilmIds.current("kinema500t-halo"))
        assertEquals("teal100", FilmIds.current("viridian50"))
        assertEquals("warm400", FilmIds.current("warm400"))
        assertEquals("unbekannt", FilmIds.current("unbekannt"))
    }

    @Test
    fun formerNamesMapToDescriptiveIds() {
        val expected = mapOf(
            "sienna400" to "warm400", "karneol100" to "orange100", "cadmia400" to "saturated400",
            "kaolin200" to "bright200", "celadon800" to "pale800", "jade400" to "green400", "viridian200" to "teal200",
            "lapis100" to "blue100", "synthwave400" to "neon400", "argent100" to "bwcool100",
            "graphit400" to "bwneutral400", "onyx800" to "bwwarm800", "kinema200d" to "cinemaday200",
            "kinema800t" to "cinemanight800", "kinema100t-halo" to "cinemanight100-halo",
        )
        for ((old, new) in expected) assertEquals(old, new, FilmIds.current(old))
        assertEquals("cinema", FilmIds.output("kinema"))
        assertEquals("print-glossy", FilmIds.output("abzug-glanz"))
        assertEquals("print-silk", FilmIds.output("abzug-seidenmatt"))
        assertEquals("baryta-glossy", FilmIds.output("baryt-glanz"))
        assertEquals("baryta-matte", FilmIds.output("baryt-matt"))
        assertEquals("baryta-warm", FilmIds.output("baryt-warm"))
        assertEquals("rc-glossy-condenser", FilmIds.output("pe-glanz-kondensor"))
        assertEquals("neutral", FilmIds.output("neutral"))
    }

    @Test
    fun storedLookWithFormerIdsReadsCurrentIds() {
        val look = LookSpec.fromJson(JSONObject("""{"film":"kinema400t","output":"kinema","adjust":{"groups":{"grain":"graphit400"}}}"""))
        assertEquals("cinemanight400", look.film)
        assertEquals("cinema", look.output)
        assertEquals(mapOf("grain" to "bwneutral400"), look.adjustments.groups)
    }
}
