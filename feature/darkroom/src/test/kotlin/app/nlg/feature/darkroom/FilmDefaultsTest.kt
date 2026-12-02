package app.nlg.feature.darkroom

import app.nlg.core.engine.Viewfinder
import org.junit.Assert.assertEquals
import org.junit.Test

class FilmDefaultsTest {
    private val warm = Viewfinder.FilmSettings(bloom = 0.05f, bloomNeutral = 1f)
    private val neon = Viewfinder.FilmSettings(bloom = 0.15f, bloomNeutral = 1f, splitShadowHue = 250f,
        splitShadow = 0.7f, splitHighHue = 315f, splitHigh = 0.5f, matte = 0.6f, bloomTint = 0.6f, bloomTintHue = 310f)

    @Test
    fun untouchedSlidersTakeNewFilmDefaults() {
        val r = carryOverLens(warm.copy(ev = 0.7f), warm, neon)
        assertEquals(neon.copy(ev = 0.7f), r)
    }

    @Test
    fun ownSettingsStay() {
        val own = warm.copy(bloom = 0.1f, splitHigh = 0.2f)
        val r = carryOverLens(own, warm, neon)
        assertEquals(0.1f, r.bloom)
        assertEquals(0.2f, r.splitHigh)
        assertEquals(0.7f, r.splitShadow)
        assertEquals(0.6f, r.matte)
        assertEquals(310f, r.bloomTintHue)
    }
}
