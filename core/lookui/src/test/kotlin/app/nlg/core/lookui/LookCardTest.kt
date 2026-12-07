package app.nlg.core.lookui

import app.nlg.core.engine.Viewfinder
import app.nlg.core.presets.OutputKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Logic of the look card (docs/34 §4.1): steps relative to the film, nearest step, warmth, character. */
class LookCardTest {
    private val film = Viewfinder.FilmSettings(ev = 0.3f, contrast = 1.2f, shadows = 0.1f, filtrationCc = listOf(0f, 10f, 20f),
        printerPoints = listOf(25f, 25f, 25f))

    @Test
    fun zeroIsTheFilm() {
        assertEquals(6, LookSteps.brightnessIndex(film, film))
        assertEquals(2, LookSteps.contrastIndex(film, film))
        assertEquals(5, LookSteps.shadowsIndex(film, film))
        assertEquals(5, LookSteps.highlightsIndex(film, film))
        assertEquals("0", LookSteps.brightness(6))
        assertEquals("0", LookSteps.signed(2, LookSteps.CONTRAST))
    }

    @Test
    fun stepsAreRelativeToTheFilm() {
        val s = LookSteps.withBrightness(film, film, 9)
        assertEquals(1.3f, s.ev, 1e-5f)
        assertEquals("+1", LookSteps.brightness(9))
        assertEquals(2.3f, LookSteps.withBrightness(film, film, 12).ev, 1e-5f)
        assertEquals("+1⅔", LookSteps.brightness(11))
        assertEquals("−2", LookSteps.brightness(0))
        assertEquals(1.2f * 1.4f, LookSteps.withContrast(film, film, 4).contrast, 1e-5f)
        assertEquals(-0.4f, LookSteps.withShadows(film, film, 4).shadows, 1e-5f)
        assertEquals(2.6f, LookSteps.withShadows(film, film, 10).shadows, 1e-5f)  // black point in the range −3 … +3
        assertEquals("−5", LookSteps.signed(0, LookSteps.SHADOWS))
        assertEquals(3f, LookSteps.withHighlights(film, film, 10).highlights, 1e-5f)  // ±5 reaches the engine limit ±3
        assertEquals("+5", LookSteps.signed(10, LookSteps.HIGHLIGHTS))
    }

    @Test
    fun valuesFromProShowTheNearestStep() {
        val between = film.copy(ev = film.ev + 0.45f)  // between +⅓ and +⅔
        assertEquals(7, LookSteps.brightnessIndex(between, film))
        assertEquals(2, LookSteps.nearest(LookSteps.GRAIN, 1.1f))
        assertEquals(3, LookSteps.nearest(LookSteps.GLOW, 1.8f))
    }

    /**
     * "Wärmer" (warmer) follows the Planckian radiator (Wien approximation at 450/540/600 nm): blue falls twice as much as red
     * rises, green stays. Formerly only blue changed, the image turned yellow-green.
     */
    @Test
    fun warmthFollowsThePlanckLocus() {
        val mired = 100f
        // Δ log10 per channel relative to green: −c2/(λ ln 10) · Δ(1/T), c2 = 14388 µm·K
        fun dlog(um: Double) = -14388.0 / um * mired * 1e-6 / kotlin.math.ln(10.0)
        val red = (dlog(0.60) - dlog(0.54)) * 100.0  // in CC
        val blue = (dlog(0.45) - dlog(0.54)) * 100.0
        val warm = Warmth.with(film, film, OutputKind.SCAN, mired)
        assertEquals(red, (warm.filtrationCc[0] - film.filtrationCc[0]).toDouble(), 0.3)
        assertEquals(blue, (warm.filtrationCc[2] - film.filtrationCc[2]).toDouble(), 0.3)
        assertEquals(film.filtrationCc[1], warm.filtrationCc[1], 0f)  // green (brightness) stays
        val print = Warmth.with(film, film, OutputKind.PRINT, mired)
        assertEquals(-red / 2.5, (print.printerPoints[0] - film.printerPoints[0]).toDouble(), 0.15)
        assertEquals(-blue / 2.5, (print.printerPoints[2] - film.printerPoints[2]).toDouble(), 0.15)
        assertEquals(film.printerPoints[1], print.printerPoints[1], 0f)
    }

    @Test
    fun warmthKeepsOtherFiltrationAndReadsOldSettings() {
        val own = film.copy(filtrationCc = listOf(5f, 13f, 20f))  // own filtration from pro
        val warm = Warmth.with(own, film, OutputKind.SCAN, 40f)
        assertEquals(40f, Warmth.of(warm, film, OutputKind.SCAN), 1e-3f)
        assertEquals(13f, warm.filtrationCc[1], 0f)  // green from pro stays
        assertEquals(-25f, Warmth.of(Warmth.with(warm, film, OutputKind.SCAN, -25f), film, OutputKind.SCAN), 1e-3f)
        // Older recipe: only blue shifted (0.35 CC per mired), yields about the same warmth
        val old = film.copy(filtrationCc = listOf(0f, 10f, 20f - 0.35f * 100f))
        assertEquals(100f, Warmth.of(old, film, OutputKind.SCAN), 1.5f)
    }

    @Test
    fun warmthForScanPrintAndSlide() {
        assertTrue(Warmth.available(OutputKind.SCAN) && Warmth.available(OutputKind.PRINT) && Warmth.available(OutputKind.PROJECTION) &&
            Warmth.available(OutputKind.NEUTRAL))
        assertFalse(Warmth.available(OutputKind.PAPER) || Warmth.available(OutputKind.UNKNOWN))
        for (kind in listOf(OutputKind.SCAN, OutputKind.PRINT, OutputKind.PROJECTION)) {
            val warm = Warmth.with(film, film, kind, 20f)
            assertEquals(20f, Warmth.of(warm, film, kind), 1e-3f)
        }
        assertEquals(film, Warmth.with(film, film, OutputKind.PAPER, 20f))
        assertEquals(listOf(LookRow.FILM, LookRow.STRENGTH, LookRow.PUSH, LookRow.BRIGHTNESS, LookRow.CONTRAST, LookRow.HIGHLIGHTS, LookRow.SHADOWS,
            LookRow.TONE_SHADOWS, LookRow.TONE_HIGHLIGHTS, LookRow.TONE_BALANCE, LookRow.GRAIN, LookRow.GLOW, LookRow.BLOOM, LookRow.BLOOM_TINT, LookRow.VIGNETTE, LookRow.SHARPNESS, LookRow.CHARACTER), LookRow.visible(family = false, kind = OutputKind.PAPER))
        assertEquals(19, LookRow.visible(family = true, kind = OutputKind.SCAN).size)  // all nineteen rows
    }

    @Test
    fun warmthKindsViaOutputKind() {
        // Slide and neutral control via filtration like scan, print via printing light; unknown like paper
        val neutral = Warmth.with(film, film, OutputKind.NEUTRAL, 20f)
        assertEquals(Warmth.with(film, film, OutputKind.SCAN, 20f), neutral)
        assertEquals(neutral, Warmth.with(film, film, OutputKind.PROJECTION, 20f))
        assertEquals(film.filtrationCc, Warmth.with(film, film, OutputKind.PRINT, 20f).filtrationCc)
        assertFalse(Warmth.available(OutputKind.UNKNOWN))
        assertEquals(film, Warmth.with(film, film, OutputKind.UNKNOWN, 20f))
        assertEquals(0f, Warmth.of(neutral, film, OutputKind.UNKNOWN), 0f)
    }

    @Test
    fun kindLabels() {
        assertEquals(R.string.factory_kind_scan, kindLabelRes(OutputKind.SCAN))
        assertEquals(R.string.factory_kind_print, kindLabelRes(OutputKind.PRINT))
        assertEquals(R.string.factory_kind_paper, kindLabelRes(OutputKind.PAPER))
        assertEquals(R.string.factory_kind_neutral, kindLabelRes(OutputKind.NEUTRAL))
        for (k in listOf(OutputKind.PROJECTION, OutputKind.UNKNOWN, null)) assertEquals(R.string.factory_kind_projection, kindLabelRes(k))
    }

    @Test
    fun characterFreshAgedMatte() {
        assertEquals(listOf(Character.FRESH, Character.AGED, Character.MATTE), Character.entries)
        assertEquals(Character.FRESH, Character.of(null))
        assertEquals(Character.AGED, Character.of("zimmer10"))
        assertEquals(Character.MATTE, Character.of(null, matte = 1f))
        assertEquals(null, Character.of("zimmer10", matte = 1f))  // aged and matte: chosen in pro
        assertEquals(null, Character.of(null, matte = 0.5f))
        assertEquals(null, Character.of("handschuhfach3"))  // former "Lichtleck" (light leak): chosen in pro
    }

    @Test
    fun diceKeepsStrengthAndValuesOutsideTheCard() {
        val s = film.copy(strength = 0.75f, push = 1f, adjacency = 0.3f)
        repeat(20) {
            val r = LookSteps.random(s, film, OutputKind.SCAN, Random(it))
            assertEquals(0.75f, r.strength)
            assertEquals(1f, r.push)
            assertEquals(0.3f, r.adjacency)
        }
    }

    @Test
    fun diceNeverTurnsGrainOff() {
        repeat(200) { assertTrue(LookSteps.random(film, film, OutputKind.SCAN, Random(it)).grain > 0f) }
    }

    @Test
    fun toneColorsAndBalance() {
        assertEquals(ToneColor.OFF, ToneColor.of(0f, 220f))
        assertEquals(ToneColor.BLUE, ToneColor.of(0.4f, 215f))
        assertEquals(ToneColor.RED, ToneColor.of(0.4f, 355f))  // across 0°
        val blue = LookSteps.withToneShadows(film, ToneColor.BLUE)
        assertEquals(ToneColor.STRENGTH, blue.splitShadow)
        assertEquals(220f, blue.splitShadowHue)
        // Strength from pro stays on a color change, "Aus" (off) sets it to 0
        assertEquals(0.8f, LookSteps.withToneShadows(blue.copy(splitShadow = 0.8f), ToneColor.GOLD).splitShadow)
        assertEquals(0f, LookSteps.withToneHighlights(blue.copy(splitHigh = 0.5f), ToneColor.OFF).splitHigh)
        assertEquals(listOf(100, 70, 60, 50, 40, 30, 0), LookSteps.TONE_BALANCE.map(LookSteps::shadowShare))
        assertEquals(3, LookSteps.nearest(LookSteps.TONE_BALANCE, film.splitBalance))  // 50/50 as the default
    }

    @Test
    fun bloomColors() {
        // Default of the controls: natural; default preset (neutral 100 %): white
        assertEquals(BloomColor.NATURAL, BloomColor.of(film))
        assertEquals(BloomColor.WHITE, BloomColor.of(film.copy(bloomNeutral = 1f)))
        assertEquals(BloomColor.ORANGE, BloomColor.of(film.copy(bloomTint = 0.5f)))  // hue 30° → orange
        val blue = LookSteps.withBloomColor(film.copy(bloom = 1f, bloomNeutral = 1f), BloomColor.BLUE)
        assertEquals(LookSteps.BLOOM_TINT_STRENGTH, blue.bloomTint)
        assertEquals(220f, blue.bloomTintHue)
        assertEquals(1f, blue.bloomNeutral)  // neutral share stays
        assertEquals(1f, blue.bloom)
        // Strength from pro stays on a color change; "Natürlich" (natural) and "Weiß" (white) switch the tint off
        assertEquals(0.8f, LookSteps.withBloomColor(blue.copy(bloomTint = 0.8f), BloomColor.GOLD).bloomTint)
        val nat = LookSteps.withBloomColor(blue, BloomColor.NATURAL)
        assertEquals(0f, nat.bloomTint)
        assertEquals(0f, nat.bloomNeutral)
        val white = LookSteps.withBloomColor(blue, BloomColor.WHITE)
        assertEquals(0f, white.bloomTint)
        assertEquals(1f, white.bloomNeutral)
    }

    @Test
    fun diceTonesRarely() {
        val toned = (0 until 200).count { LookSteps.random(film, film, OutputKind.SCAN, Random(it)).let { r -> r.splitShadow > 0f || r.splitHigh > 0f } }
        assertTrue("rare, but present: $toned", toned in 15..80)
    }

    @Test
    fun sectionsReportOnlyTheirOwnChanges() {
        assertFalse(LookSteps.filmChanged(film, film))
        assertFalse(LookSteps.toneChanged(film, film, OutputKind.SCAN))
        assertFalse(LookSteps.effectsChanged(film, film, null))

        val brighter = LookSteps.withBrightness(film, film, 9)
        assertTrue(LookSteps.toneChanged(brighter, film, OutputKind.SCAN))
        assertFalse(LookSteps.effectsChanged(brighter, film, null))

        val grainy = film.copy(grain = film.grain + 0.5f)
        assertTrue(LookSteps.effectsChanged(grainy, film, null))
        assertFalse(LookSteps.toneChanged(grainy, film, OutputKind.SCAN))

        assertTrue(LookSteps.filmChanged(film.copy(strength = film.strength + 0.5f), film))
        assertTrue(LookSteps.effectsChanged(film, film, Character.AGED.aging))
    }
}
