package app.nlg.feature.viewfinder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Display of the color temperature in Kelvin instead of mired (control on the left in the viewfinder). */
class WarmthKelvinTest {
    @Test
    fun neutralShowsFilmBalance() {
        assertEquals(5500, warmthKelvin(5500.0, 0f))
        assertEquals(3200, warmthKelvin(3200.0, 0f))
    }

    @Test
    fun warmerMeansHigherKelvin() {
        // Tungsten film 3200 K (312.5 mired), 60 mired warmer: 252.5 mired ≈ 3960 K
        assertEquals(3950, warmthKelvin(3200.0, 60f))
        // 60 mired cooler: 372.5 mired ≈ 2685 K
        assertEquals(2700, warmthKelvin(3200.0, -60f))
        assertTrue(warmthKelvin(5500.0, 20f) > warmthKelvin(5500.0, 0f))
    }

    private val words = WarmthWords("kühler", "neutral", "wärmer")

    @Test
    fun proShowsKelvinWithUnit() {
        assertEquals("5500 K", warmthLabel(5500, 0f, pro = true, words = words).replace('\u00a0', ' '))
        assertTrue(warmthLabel(5950, 50f, pro = true, words = words).endsWith(" K"))
    }

    @Test
    fun simpleShowsDirectionInsteadOfNumber() {
        // docs/34 §7, §9: in simple mode no number and no unit, only "kühler" (cooler), "neutral", "wärmer" (warmer)
        assertEquals("neutral", warmthLabel(5500, 0f, pro = false, words = words))
        assertEquals("neutral", warmthLabel(5500, 5f, pro = false, words = words))
        assertEquals("neutral", warmthLabel(5500, -5f, pro = false, words = words))
        assertEquals("wärmer", warmthLabel(5950, 50f, pro = false, words = words))
        assertEquals("kühler", warmthLabel(5000, -50f, pro = false, words = words))
        assertEquals("wärmer", warmthLabel(5600, 12.5f, pro = false, words = words))
        assertEquals("kühler", warmthLabel(5400, -12.5f, pro = false, words = words))
    }
}
