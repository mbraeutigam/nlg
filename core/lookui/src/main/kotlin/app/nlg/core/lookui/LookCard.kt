package app.nlg.core.lookui

import app.nlg.core.engine.Viewfinder
import app.nlg.core.engine.get
import app.nlg.core.presets.OutputKind
import app.nlg.core.presets.OutputKind.ColorControl
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * Look card of the simple mode (docs/34 §4.1), shared by Presets Factory and darkroom: eighteen rows in the
 * sections Film · Tone · Effects, a few fixed steps per row in everyday language. "0" or "Normal" is always the
 * value of the film. What only pro shows is preserved.
 */

/** Ready-made combinations of aging and matte (row "Charakter" (character)). */
enum class Character(val label: Int, val aging: String?, val matte: Float = 0f) {
    FRESH(R.string.look_character_fresh, null),
    AGED(R.string.look_character_aged, "zimmer10"),
    /** Black lifted to a matte gray (matte 1), otherwise like fresh. */
    MATTE(R.string.look_character_matte, null, matte = 1f);

    companion object {
        /** Character of the look, null for another combination (chosen in pro). */
        fun of(aging: String?, matte: Float = 0f): Character? =
            entries.firstOrNull { it.aging == aging && abs(it.matte - matte) < 1e-3f }
    }
}

/**
 * Warmth in mired via lab filtration (scan), printing light (print) or color filters in the light of a light table or
 * projector (slide); b&w paper has none.
 */
object Warmth {
    /**
     * Planckian shift per mired relative to green (green and thus the brightness stay): at 450, 540 and
     * 600 nm 1 mired changes the density of red by +0.00115 and of blue by −0.00231, i.e. +0.115 CC red and −0.231 CC
     * blue. Formerly the whole span (≈ 0.35 CC) lay on blue alone, the image tipped into yellow-green at "wärmer" (warmer).
     */
    const val CC_RED_PER_MIRED = 0.115f
    const val CC_BLUE_PER_MIRED = 0.231f
    /** Span red − blue per mired (CC); [of] reads the warmth from it, also from older settings (blue only). */
    const val CC_PER_MIRED = CC_RED_PER_MIRED + CC_BLUE_PER_MIRED
    /** The same as printing light: 1 point = 0.025 log H = 2.5 CC; more blue light = warmer, more red = cooler. */
    const val POINTS_RED_PER_MIRED = CC_RED_PER_MIRED / 2.5f
    const val POINTS_BLUE_PER_MIRED = CC_BLUE_PER_MIRED / 2.5f
    const val POINTS_PER_MIRED = POINTS_RED_PER_MIRED + POINTS_BLUE_PER_MIRED

    /** Warmth exists for scan, print, slide and the neutral output (light filter as with slides, docs/45). */
    fun available(kind: OutputKind): Boolean = kind.colorControl != ColorControl.NONE

    /** Warm/cool in mired (+ = warmer) relative to the film [film]. */
    fun of(s: Viewfinder.FilmSettings, film: Viewfinder.FilmSettings, kind: OutputKind): Float = when (kind.colorControl) {
        ColorControl.FILTRATION ->
            ((s.filtrationCc[0] - film.filtrationCc[0]) + (film.filtrationCc[2] - s.filtrationCc[2])) / CC_PER_MIRED
        ColorControl.PRINTER_POINTS -> ((s.printerPoints[2] - film.printerPoints[2]) - (s.printerPoints[0] - film.printerPoints[0])) / POINTS_PER_MIRED
        ColorControl.NONE -> 0f
    }

    /** Set the warmth to [mired] relative to the film; other filtration (e.g. from pro) stays. */
    fun with(s: Viewfinder.FilmSettings, film: Viewfinder.FilmSettings, kind: OutputKind, mired: Float): Viewfinder.FilmSettings =
        shift(s, kind, mired - of(s, film, kind))

    /** Shift by [mired] warmer (+) or cooler (−), along the color temperature. */
    fun shift(s: Viewfinder.FilmSettings, kind: OutputKind, mired: Float): Viewfinder.FilmSettings = when (kind.colorControl) {
        ColorControl.FILTRATION -> s.copy(filtrationCc = listOf(s.filtrationCc[0] + CC_RED_PER_MIRED * mired,
            s.filtrationCc[1], s.filtrationCc[2] - CC_BLUE_PER_MIRED * mired))
        ColorControl.PRINTER_POINTS -> s.copy(printerPoints = listOf(s.printerPoints[0] - POINTS_RED_PER_MIRED * mired,
            s.printerPoints[1], s.printerPoints[2] + POINTS_BLUE_PER_MIRED * mired))
        ColorControl.NONE -> s
    }
}

/**
 * Fixed steps of the look card (docs/34 §4.1). Brightness, contrast and shadows apply relative to the film; strength,
 * grain and light sources are factors where 1 is the film.
 */
/** Colors of the split toning in simple mode: hue in degrees, null = off. */
enum class ToneColor(val label: Int, val hue: Float?) {
    OFF(R.string.look_tone_off, null),
    BLUE(R.string.look_tone_blue, 220f),
    CYAN(R.string.look_tone_cyan, 185f),
    GREEN(R.string.look_tone_green, 130f),
    GOLD(R.string.look_tone_gold, 48f),
    ORANGE(R.string.look_tone_orange, 28f),
    RED(R.string.look_tone_red, 0f),
    MAGENTA(R.string.look_tone_magenta, 320f);

    companion object {
        /** Strength of a color chosen in simple mode (pro: free 0 … 1). */
        const val STRENGTH = 0.4f

        /** Color of the card for strength and hue; hues from pro take the nearest color. */
        fun of(strength: Float, hue: Float): ToneColor = if (strength <= 0f) OFF else
            entries.filter { it.hue != null }.minBy { hueDistance(it.hue!!, hue) }

        private fun hueDistance(a: Float, b: Float): Float = abs(((a - b) % 360f + 540f) % 360f - 180f)
    }
}

/** Colors of the bloom in simple mode: natural (color of the light), white (neutral) and the colors of the tint. */
enum class BloomColor(val label: Int, val hue: Float?) {
    NATURAL(R.string.look_bloom_natural, null),
    WHITE(R.string.look_bloom_white, null),
    BLUE(R.string.look_tone_blue, 220f),
    CYAN(R.string.look_tone_cyan, 185f),
    GREEN(R.string.look_tone_green, 130f),
    GOLD(R.string.look_tone_gold, 48f),
    ORANGE(R.string.look_tone_orange, 28f),
    RED(R.string.look_tone_red, 0f),
    MAGENTA(R.string.look_tone_magenta, 320f);

    companion object {
        /** Field of the card for the controls; values from pro take the nearest color, from 50 % neutral "Weiß" (white) applies. */
        fun of(s: Viewfinder.FilmSettings): BloomColor = when {
            s.bloomTint > 0f -> entries.filter { it.hue != null }
                .minBy { abs(((it.hue!! - s.bloomTintHue) % 360f + 540f) % 360f - 180f) }
            s.bloomNeutral >= 0.5f -> WHITE
            else -> NATURAL
        }
    }
}

object LookSteps {
    val STRENGTH = listOf(0.25f, 0.5f, 0.75f, 1f, 1.5f, 2f)
    /** Thirds of a stop relative to the film, −2 … +2 EV. */
    val BRIGHTNESS = (-6..6).map { it / 3f }
    /** Factor on the contrast of the film. */
    val CONTRAST = listOf(0.7f, 0.85f, 1f, 1.2f, 1.4f)
    /**
     * Highlights: shoulder relative to the film (− more detail, + earlier into white); −5 … +5 in steps of 0.6 up to the
     * engine limit ±3 (k = ±0.9, the curve stays increasing).
     */
    val HIGHLIGHTS = (-5..5).map { it * 0.6f }
    /** Relative to the film's black point, −5 … +5 in steps of 0.5. */
    val SHADOWS = (-5..5).map { it * 0.5f }
    /** Mired relative to the film (+ = warmer), −100 … +100 in steps of 20. */
    val WARMTH = (-5..5).map { it * 20f }
    val GRAIN = listOf(0f, 0.5f, 1f, 1.5f, 2f)
    val GLOW = listOf(0f, 0.5f, 1f, 2f, 3f)
    /** Push/pull in steps (development). */
    val PUSH = listOf(-2f, -1f, 0f, 1f, 2f)
    /** Vignette in EV in the corner: − brightens the edge, 0 = off. */
    val VIGNETTE = listOf(-0.5f, 0f, 0.5f, 1f, 1.5f)
    /** Sharpness: factor on the film's adjacency effects (0 = off, 1 = like the film). */
    val SHARPNESS = listOf(0f, 0.5f, 1f, 1.5f, 2f)
    /** Bloom: 0 = off (film), 1 = 100 %. */
    val BLOOM = listOf(0f, 0.05f, 0.1f, 0.15f, 0.25f, 0.5f, 0.75f, 1f)
    /** Split toning: balance (+ more highlights); share of the shadows 100, 70, 60, 50, 40, 30, 0 %. */
    val TONE_BALANCE = listOf(-2.5f, -1f, -0.5f, 0f, 0.5f, 1f, 2.5f)

    /** Share of the shadows in percent for the balance (−2.5 … +2.5 → 100 … 0 %). */
    fun shadowShare(balance: Float): Int = (50f - 20f * balance).roundToInt()

    fun withToneShadows(s: Viewfinder.FilmSettings, c: ToneColor) = c.hue?.let {
        s.copy(splitShadow = if (s.splitShadow > 0f) s.splitShadow else ToneColor.STRENGTH, splitShadowHue = it)
    } ?: s.copy(splitShadow = 0f)

    fun withToneHighlights(s: Viewfinder.FilmSettings, c: ToneColor) = c.hue?.let {
        s.copy(splitHigh = if (s.splitHigh > 0f) s.splitHigh else ToneColor.STRENGTH, splitHighHue = it)
    } ?: s.copy(splitHigh = 0f)

    /** Bloom tint in simple mode: strength of a newly chosen color (pro: free 0 … 1). */
    const val BLOOM_TINT_STRENGTH = 0.5f

    /**
     * Sets the bloom color: "Natürlich" (natural, color of the light) and "Weiß" (white, neutral bloom) without a tint; a color tints
     * and leaves the neutral share as it is. A tint strength from pro is kept when the color changes.
     */
    fun withBloomColor(s: Viewfinder.FilmSettings, c: BloomColor) = when (c) {
        BloomColor.NATURAL -> s.copy(bloomTint = 0f, bloomNeutral = 0f)
        BloomColor.WHITE -> s.copy(bloomTint = 0f, bloomNeutral = 1f)
        else -> s.copy(bloomTint = if (s.bloomTint > 0f) s.bloomTint else BLOOM_TINT_STRENGTH, bloomTintHue = c.hue!!)
    }

    /** Step closest to [value] (values from pro also lie between the steps). */
    fun nearest(steps: List<Float>, value: Float): Int = steps.indices.minBy { abs(steps[it] - value) }

    fun percent(v: Float): String = "${(v * 100f).roundToInt()} %"

    /** −2 … +2 around the middle step. */
    fun signed(i: Int, steps: List<Float>): String =
        (i - steps.size / 2).let { if (it > 0) "+$it" else if (it < 0) "−${-it}" else "0" }

    /** Thirds of a stop: −2, −1⅔, …, −⅓, 0, +⅓, …, +2. */
    fun brightness(i: Int): String {
        val n = i - BRIGHTNESS.size / 2
        if (n == 0) return "0"
        val whole = abs(n) / 3
        val third = when (abs(n) % 3) { 1 -> "⅓"; 2 -> "⅔"; else -> "" }
        val mag = if (whole == 0) third else "$whole$third"
        return (if (n > 0) "+" else "−") + mag
    }

    // Step of the current value and new value for a step, each relative to the film [d]
    fun brightnessIndex(s: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings) = nearest(BRIGHTNESS, s.ev - d.ev)
    fun withBrightness(s: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings, i: Int) = s.copy(ev = d.ev + BRIGHTNESS[i])
    fun contrastIndex(s: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings) =
        nearest(CONTRAST, s.contrast / d.contrast.coerceAtLeast(1e-3f))
    fun withContrast(s: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings, i: Int) = s.copy(contrast = d.contrast * CONTRAST[i])
    fun highlightsIndex(s: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings) = nearest(HIGHLIGHTS, s.highlights - d.highlights)
    fun withHighlights(s: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings, i: Int) =
        s.copy(highlights = (d.highlights + HIGHLIGHTS[i]).coerceIn(-3f, 3f))
    fun shadowsIndex(s: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings) = nearest(SHADOWS, s.shadows - d.shadows)
    fun withShadows(s: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings, i: Int) =
        s.copy(shadows = (d.shadows + SHADOWS[i]).coerceIn(-3f, 3f))

    private fun differs(a: Float, b: Float) = abs(a - b) > 1e-3f

    /** Whether in the Film section a value deviates from the film [d]; so a collapsed section can show "geändert" (changed). */
    fun filmChanged(s: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings) =
        differs(s.strength, d.strength) || differs(s.push, d.push)

    /** Whether in the Tone section a value deviates from the film [d] (brightness, contrast, warmth, tint, pre-exposure); for the collapsed section. */
    fun toneChanged(s: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings, kind: OutputKind): Boolean {
        val toned = s.splitShadow > 0f || s.splitHigh > 0f
        return differs(s.ev, d.ev) || differs(s.contrast, d.contrast) || differs(s.highlights, d.highlights) ||
            differs(s.shadows, d.shadows) || (Warmth.available(kind) && abs(Warmth.of(s, d, kind)) >= 0.5f) ||
            differs(s.splitShadow, d.splitShadow) || differs(s.splitHigh, d.splitHigh) ||
            (s.splitShadow > 0f && differs(s.splitShadowHue, d.splitShadowHue)) ||
            (s.splitHigh > 0f && differs(s.splitHighHue, d.splitHighHue)) ||
            (toned && differs(s.splitBalance, d.splitBalance)) ||
            SpecialEffects.PREFLASH.any { differs(s[it] ?: 0f, d[it] ?: 0f) }
    }

    /** Whether in the Effects section a value deviates from the film [d] (grain, halation, vignette, character); for the collapsed section. */
    fun effectsChanged(s: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings, aging: String?): Boolean =
        differs(s.grain, d.grain) || differs(s.halation, d.halation) || differs(s.bloom, d.bloom) ||
            (s.bloom > 0f && (differs(s.bloomTint, d.bloomTint) || differs(s.bloomNeutral, d.bloomNeutral) ||
                (s.bloomTint > 0f && differs(s.bloomTintHue, d.bloomTintHue)))) ||
            differs(s.vignetteEv, d.vignetteEv) || differs(s.adjacency, d.adjacency) ||
            Character.of(aging, s.matte) != Character.of(null, d.matte)

    /** Random steps for tone and effects (dice in simple mode); strength and everything outside the card stay. */
    fun random(s: Viewfinder.FilmSettings, d: Viewfinder.FilmSettings, kind: OutputKind, rnd: kotlin.random.Random): Viewfinder.FilmSettings {
        var n = withBrightness(s, d, rnd.nextInt(BRIGHTNESS.size))
        n = withContrast(n, d, rnd.nextInt(CONTRAST.size))
        n = withHighlights(n, d, rnd.nextInt(HIGHLIGHTS.size))
        n = withShadows(n, d, rnd.nextInt(SHADOWS.size))
        if (Warmth.available(kind)) n = Warmth.with(n, d, kind, WARMTH[rnd.nextInt(WARMTH.size)])
        // Split toning rarely (about every fifth time): colors for shadows and highlights, balance
        val colors = ToneColor.entries.filter { it.hue != null }
        n = if (rnd.nextInt(5) == 0) {
            withToneHighlights(withToneShadows(n.copy(splitShadow = 0f, splitHigh = 0f), colors[rnd.nextInt(colors.size)]),
                colors[rnd.nextInt(colors.size)]).copy(splitBalance = TONE_BALANCE[rnd.nextInt(TONE_BALANCE.size)])
        } else n.copy(splitShadow = 0f, splitHigh = 0f, splitBalance = 0f)
        // Never randomize grain: only "Wenig" … "Stark" (little … strong) ("Aus" (off) stays a deliberate choice)
        return n.copy(grain = GRAIN[1 + rnd.nextInt(GRAIN.size - 1)], halation = GLOW[rnd.nextInt(GLOW.size)])
    }
}

/** Rows of the card, in this order (test tags `simple_row_<key>`). */
enum class LookRow(val key: String) {
    FILM("film"), SPEED("speed"), STRENGTH("strength"), PUSH("push"),
    BRIGHTNESS("exposure"), CONTRAST("contrast"), HIGHLIGHTS("highlights"), SHADOWS("shadows"), WARMTH("warmth"),
    TONE_SHADOWS("tone_shadows"), TONE_HIGHLIGHTS("tone_highlights"), TONE_BALANCE("tone_balance"),
    GRAIN("grain"), GLOW("glow"), BLOOM("bloom"), BLOOM_TINT("bloom_tint"), VIGNETTE("vignette"), SHARPNESS("sharpness"), CHARACTER("character");

    companion object {
        /** Visible rows: speed only for families, warmth only for scan and print. */
        fun visible(family: Boolean, kind: OutputKind): List<LookRow> =
            entries.filter { (it != SPEED || family) && (it != WARMTH || Warmth.available(kind)) }
    }
}
