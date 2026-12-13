package app.nlg.feature.darkroom

import app.nlg.core.engine.Viewfinder
import app.nlg.core.engine.get
import app.nlg.core.engine.with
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

    private fun styled(s: Viewfinder.FilmSettings) = s.with("lantern_slide.amount", 1f).with("metal_toning.amount", 1f).copy(vignetteEv = 1f)

    /** Effects stay with another film and output; those that need black-and-white go off on a color image (docs/51 §3.1, §3.2). */
    @Test
    fun effectsStayOnAnotherFilm() {
        val current = styled(warm).copy(ev = 0.7f, brightnessEv = 0.4f)
        for (sameOutput in listOf(true, false)) {
            val color = carryOver(current, warm, neon, sameFilm = false, sameOutput, mono = false)
            assertEquals(1f, color["lantern_slide.amount"])
            assertEquals(1f, color.vignetteEv)
            assertEquals(0f, color["metal_toning.amount"])
            assertEquals(0.7f, color.ev)
            assertEquals(0.7f, color.splitShadow)
            assertEquals(if (sameOutput) 0.4f else 0f, color.brightnessEv)
            assertEquals(1f, carryOver(current, warm, neon, sameFilm = false, sameOutput, mono = true)["metal_toning.amount"])
        }
    }

    /** Same film with another output: only the values of the output change, everything set by the user stays. */
    @Test
    fun onlyOutputValuesChangeForTheSameFilm() {
        val current = styled(warm).copy(splitHigh = 0.2f, brightnessEv = 0.4f, shadows = 0.3f)
        val r = carryOver(current, warm, warm.copy(brightnessEv = 0.1f), sameFilm = true, sameOutput = false, mono = true)
        assertEquals(current.copy(brightnessEv = 0.1f), r)
    }
}
