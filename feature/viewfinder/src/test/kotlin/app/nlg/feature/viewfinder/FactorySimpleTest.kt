package app.nlg.feature.viewfinder

import org.json.JSONObject
import app.nlg.core.presets.EffectStack
import app.nlg.core.engine.Viewfinder
import app.nlg.core.engine.get
import app.nlg.core.engine.with
import app.nlg.core.lookui.BloomColor
import app.nlg.core.lookui.Character
import app.nlg.core.lookui.LookSteps
import app.nlg.core.lookui.ToneColor
import app.nlg.core.lookui.Warmth
import app.nlg.core.presets.OutputKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Simple mode of the factory: what counts as a Pro value, and the dice of the look card. */
class FactorySimpleTest {
    private val d = Viewfinder.FilmSettings(filtrationCc = listOf(10f, 20f, 30f), printerPoints = listOf(25f, 25f, 25f),
        contrast = 1.1f, grain = 0.8f)

    /** Every row of the card moved away from the film. */
    private fun cardEdited(kind: OutputKind): Viewfinder.FilmSettings {
        var s = d.copy(strength = 0.5f, push = 1f, grain = 2f, halation = 3f, bloom = 0.25f, vignetteEv = 1f,
            adjacency = 0f, matte = 1f, splitBalance = 1f)
        s = LookSteps.withBrightness(s, d, 6)
        s = LookSteps.withContrast(s, d, 0)
        s = LookSteps.withHighlights(s, d, 4)
        s = LookSteps.withShadows(s, d, 0)
        s = Warmth.with(s, d, kind, 100f)
        s = LookSteps.withToneShadows(s, ToneColor.BLUE)
        s = LookSteps.withToneHighlights(s, ToneColor.GOLD)
        return LookSteps.withBloomColor(s, BloomColor.RED)
    }

    @Test
    fun cardValuesAreNoProValues() {
        for (kind in listOf(OutputKind.SCAN, OutputKind.PRINT, OutputKind.PAPER))
            assertFalse(kind.name, tunedBeyondCard(cardEdited(kind), d, kind))
        assertFalse(tunedBeyondCard(LookSteps.withBloomColor(d.copy(bloom = 1f), BloomColor.WHITE), d, OutputKind.SCAN))
    }

    @Test
    fun realProValuesCount() {
        val s = cardEdited(OutputKind.SCAN)
        assertTrue(tunedBeyondCard(s.copy(brightnessEv = 0.5f), d, OutputKind.SCAN))
        assertTrue(tunedBeyondCard(s.copy(lateralCa = 1f), d, OutputKind.SCAN))
        assertTrue(tunedBeyondCard(s.copy(filtrationCc = listOf(s.filtrationCc[0], 25f, s.filtrationCc[2])), d, OutputKind.SCAN))
        assertTrue(tunedBeyondCard(s.copy(matte = 0.5f), d, OutputKind.SCAN))
        // Red filtration without the matching blue is not the card's warmth
        assertTrue(tunedBeyondCard(d.copy(filtrationCc = listOf(12f, 20f, 30f)), d, OutputKind.SCAN))
    }

    @Test
    fun diceKeepsProValuesAndStrength() {
        val kind = OutputKind.SCAN
        val old = cardEdited(kind).copy(brightnessEv = 0.4f, lateralCa = 2f, strength = 0.5f,
            filtrationCc = listOf(10f, 22f, 30f))
        val next = d.copy(filtrationCc = listOf(5f, 15f, 40f), contrast = 0.9f)
        repeat(20) { seed ->
            val n = diceCardValues(old, d, next, kind, Character.MATTE, Random(seed), mono = true)
            assertEquals(0.4f, n.brightnessEv, 1e-4f)
            assertEquals(2f, n.lateralCa, 1e-4f)
            assertEquals(0.5f, n.strength, 1e-4f)
            assertEquals(1f, n.matte, 1e-4f)
            // Green keeps its offset from the film, the card values are steps relative to the new film
            assertEquals(17f, n.filtrationCc[1], 1e-3f)
            assertTrue(LookSteps.WARMTH.any { kotlin.math.abs(it - Warmth.of(n, next, kind)) < 1e-2f })
            assertTrue(LookSteps.CONTRAST.any { kotlin.math.abs(it * next.contrast - n.contrast) < 1e-4f })
            assertFalse(tunedBeyondCard(n.copy(brightnessEv = 0f, lateralCa = 0f, filtrationCc = listOf(n.filtrationCc[0], 15f,
                n.filtrationCc[2])), next, kind))
        }
    }

    /** The dice may draw a color film: effects that need a black-and-white image switch off, all others stay (docs/51 §3.2). */
    @Test
    fun diceOnAColorFilmSwitchesMonoEffectsOff() {
        val old = d.with("metal_toning.amount", 1f).with("hand_color.amount", 0.7f).with("projector.amount", 0.4f)
            .with("dust.amount", 0.3f).copy(vignetteEv = 1f)
        repeat(20) { seed ->
            val n = diceCardValues(old, d, d, OutputKind.SCAN, Character.FRESH, Random(seed), mono = false)
            assertEquals(0f, n["metal_toning.amount"]!!, 0f)
            assertEquals(0f, n["hand_color.amount"]!!, 0f)
            assertEquals(0.4f, n["projector.amount"]!!, 0f)
            assertEquals(0.3f, n["dust.amount"]!!, 0f)
            assertEquals(1f, n.vignetteEv, 0f)
        }
    }

    /** "Pro-Werte aktiv" (Pro values active) counts neither effects nor values borrowed by the active recipe, only changes beyond them (docs/51 §4.1). */
    @Test
    fun effectsAndRecipeValuesAreNoProValues() {
        val e = EffectStack.fromJson(JSONObject("""{"format":"nlg.effects/1","id":"x","name":"X",
            "settings":{"dust.amount":0.35,"aging.fade":0.35,"core.brightness_ev":-1}}"""))
        val s = e.values.live.entries.fold(d) { acc, (n, v) -> acc.with(n, v) }
        assertTrue(tunedBeyondCard(s, d, OutputKind.SCAN))
        assertFalse(tunedBeyondCard(withoutRecipeValues(s, d, e), d, OutputKind.SCAN))
        assertFalse(tunedBeyondCard(withoutRecipeValues(s.with("dust.amount", 0.6f), d, e), d, OutputKind.SCAN))
        assertTrue(tunedBeyondCard(withoutRecipeValues(s.with("core.brightness_ev", -0.5f), d, e), d, OutputKind.SCAN))
    }
}
